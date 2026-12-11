package io.github.juwanhwang.autoqqpet

import io.github.juwanhwang.autoqqpet.net.pb
import io.github.juwanhwang.autoqqpet.optimizer.FatiguePolicy
import io.github.juwanhwang.autoqqpet.optimizer.PauseGate
import io.github.juwanhwang.autoqqpet.pet.Attr
import io.github.juwanhwang.autoqqpet.pet.CourseInfo
import io.github.juwanhwang.autoqqpet.pet.parse.Parsers
import io.github.juwanhwang.autoqqpet.store.SettingsBackup
import io.github.juwanhwang.autoqqpet.ui.data.HiddenCareerGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class FatigueAndQualityTest {

    @Test fun itemInventoryReadsRealSkuAndQuantity() {
        // 0x9bd5: f1=family(357), f2=itemId(SKU id=3), f3.f2.f5=真实库存(0 vs 4), f6=名称, f7=描述
        val body = pb {
            msg(1) {
                num(1, 357)
                num(2, 3)   // SKU id=3，旧解析会误把它当成 count=3
                msg(3) { msg(2) { num(5, 0) } }   // 真实库存为 0
                str(6, "元气美式")
                str(7, "打工加速")
            }
            msg(1) {
                num(1, 357)
                num(2, 5)
                msg(3) { msg(2) { num(5, 4) } }
                str(6, "波波奶茶")
                str(7, "每杯+500金币")
            }
        }
        val items = Parsers.itemInventory(body)
        assertEquals(2, items.size)
        assertEquals(3L, items[0].itemId)
        assertEquals(0L, items[0].count)
        assertEquals("元气美式", items[0].name)

        assertEquals(5L, items[1].itemId)
        assertEquals(4L, items[1].count)
        assertEquals("波波奶茶", items[1].name)
    }

    @Test fun storyPropsParsesUsableAndOwnedFrom975f() {
        val body = pb {
            msg(16) {
                num(1, 1)
                num(3, 357)
                // 禁用条目（持有 2 瓶但 usable=false -> 不应喝，避免 135108）
                msg(2) {
                    msg(1) {
                        num(1, 1)
                        str(7, "元气美式")
                        msg(8) { msg(2) { num(5, 2) } }
                    }
                    num(2, 0)   // usable=false
                    num(3, 135108)
                    num(4, 1)
                    num(5, 0)
                }
                // 可喝条目（SKU id=4，持有 3 瓶，usable=true，limit=2，used=0）
                msg(2) {
                    msg(1) {
                        num(1, 4)
                        str(7, "波波奶茶")
                        msg(8) { msg(2) { num(5, 3) } }
                    }
                    num(2, 1)   // usable=true
                    num(4, 2)
                    num(5, 0)
                }
                // 已喝满上限条目
                msg(2) {
                    msg(1) {
                        num(1, 6)
                        str(7, "特调拿铁")
                        msg(8) { msg(2) { num(5, 5) } }
                    }
                    num(2, 1)
                    num(4, 1)
                    num(5, 1)
                }
            }
        }
        val prog = Parsers.storyProgress("6400_test", body)
        assertEquals(3, prog.props.size)
        assertFalse(prog.props[0].canDrinkNow)
        assertTrue(prog.props[1].canDrinkNow)
        assertEquals(4L, prog.props[1].itemId)
        assertEquals(3L, prog.props[1].quantity)
        assertFalse(prog.props[2].canDrinkNow)
    }

    @Test fun fatiguePolicyResolvesAllModesAtBoundaries() {
        assertEquals(FatiguePolicy.Action.NORMAL, FatiguePolicy.resolve("normal", 900))
        assertEquals(FatiguePolicy.Action.NORMAL, FatiguePolicy.resolve("adv_8h", 479))
        assertEquals(FatiguePolicy.Action.ADV_ONLY_OR_REST, FatiguePolicy.resolve("adv_8h", 480))
        assertEquals(FatiguePolicy.Action.NORMAL, FatiguePolicy.resolve("rest_8h", 479))
        assertEquals(FatiguePolicy.Action.REST_UNTIL_MIDNIGHT, FatiguePolicy.resolve("rest_8h", 480))
        assertEquals(FatiguePolicy.Action.NORMAL, FatiguePolicy.resolve("rest_12h", 719))
        assertEquals(FatiguePolicy.Action.REST_UNTIL_MIDNIGHT, FatiguePolicy.resolve("rest_12h", 720))
        assertEquals(FatiguePolicy.Action.NORMAL, FatiguePolicy.resolve("draw_8h", 479))
        assertEquals(FatiguePolicy.Action.DRAW_CHEAP_COURSE, FatiguePolicy.resolve("draw_8h", 480))
    }

    @Test fun fatigueTierStatusProgressMatchesThreeTiers() {
        val s1 = FatiguePolicy.statusOf(240)
        assertEquals(100, s1.tierPct)
        assertEquals(0.5f, s1.fullFrac, 1e-4f)
        assertEquals(0f, s1.quarterFrac, 1e-4f)
        assertTrue(s1.detail.contains("4h"))

        val s2 = FatiguePolicy.statusOf(600)
        assertEquals(25, s2.tierPct)
        assertEquals(1f, s2.fullFrac, 1e-4f)
        assertEquals(0.5f, s2.quarterFrac, 1e-4f)
        assertEquals(0f, s2.lowFrac, 1e-4f)

        val s3 = FatiguePolicy.statusOf(840)
        assertEquals(10, s3.tierPct)
        assertEquals(1f, s3.fullFrac, 1e-4f)
        assertEquals(1f, s3.quarterFrac, 1e-4f)
        assertEquals(0.5f, s3.lowFrac, 1e-4f)
    }

    @Test fun fatiguePickDrawCoursePrefersShortestAndCheapestMatchingAttr() {
        val courses = listOf(
            CourseInfo("中级格斗", 1, Attr.STRENGTH, 20, 80, 10, 4, 20, canDo = true),
            CourseInfo("初级格斗", 2, Attr.STRENGTH, 10, 22, 5, 2, 10, canDo = true),
            CourseInfo("初级智力", 3, Attr.INTEL, 10, 15, 5, 2, 10, canDo = true),
        )
        val pick = FatiguePolicy.pickDrawCourse(courses, Attr.STRENGTH, gold = 500, goldReserve = 300)
        assertNotNull(pick)
        assertEquals("初级格斗", pick!!.name)
        // 金币不足时返回 null（不穿预留金币）
        assertNull(FatiguePolicy.pickDrawCourse(courses, Attr.STRENGTH, gold = 310, goldReserve = 300))
    }

    @Test fun pauseGateDailyDriftIsDeterministicAndBounded() {
        val drifts = (20000L..20030L).map { PauseGate.dailyDriftMinutes(it, 1) }
        assertTrue(drifts.all { it in -PauseGate.NIGHT_DRIFT_MAX_MIN..PauseGate.NIGHT_DRIFT_MAX_MIN })
        assertTrue("不同日期漂移应有变化", drifts.toSet().size > 5)
        assertEquals(PauseGate.dailyDriftMinutes(20015L, 1), PauseGate.dailyDriftMinutes(20015L, 1))

        val now = LocalDateTime.of(2026, 12, 10, 3, 0)
        val pause = PauseGate.check(
            screenOn = false, nightOn = true, nightStartMin = 90, nightEndMin = 390,
            interactive = true, now = now, jitterOn = true,
        )
        assertNotNull(pause)
        assertTrue(pause!!.text.contains("随机漂移"))
    }

    @Test fun hiddenCareerGuideEvaluatesZonesAccurately() {
        val early = HiddenCareerGuide.evaluate(500, 400, 400, "力量")!!
        assertEquals("武术家", early.careerName)
        assertFalse(early.drawReady)
        assertFalse(early.safeReady)
        assertEquals((800 * 2.4).toLong(), early.safeThreshold)

        val drawZone = HiddenCareerGuide.evaluate(2300, 500, 500, "力量")!!
        assertTrue(drawZone.drawReady)
        assertFalse(drawZone.safeReady)

        val safe = HiddenCareerGuide.evaluate(2500, 500, 500, "力量")!!
        assertTrue(safe.safeReady)
        assertEquals(0L, safe.gapToSafe)
        assertEquals(1f, safe.fraction, 1e-4f)

        // 均衡模式自动选当前最高项作为参考
        val balanced = HiddenCareerGuide.evaluate(100, 900, 200, "均衡")!!
        assertEquals("智力", balanced.attrName)
        assertEquals("造梦师", balanced.careerName)
    }

    @Test fun settingsBackupParseCoercesAndStripsAutoOn() {
        val json = """
        {
          "format": "autoqqpet_backup",
          "v": 1,
          "settings": {
            "auto_on": true,
            "fatigue_policy": "adv_8h",
            "human_jitter_on": false,
            "gold_reserve": 800,
            "unknown_key": "ignored",
            "pk_margin": 999
          },
          "friends": {
            "friend_list": "10001,10002",
            "friend_list_mode": "bl",
            "group_list": "920744482,bad,0"
          }
        }
        """.trimIndent()
        val parsed = SettingsBackup.parse(json).getOrThrow()
        assertFalse("导入不得包含 auto_on", parsed.settings.containsKey("auto_on"))
        assertEquals("adv_8h", parsed.settings["fatigue_policy"])
        assertEquals(false, parsed.settings["human_jitter_on"])
        assertEquals(800, parsed.settings["gold_reserve"])
        assertFalse("越界值应被跳过", parsed.settings.containsKey("pk_margin"))
        assertEquals(listOf("10001", "10002"), parsed.friendList)
        assertEquals("bl", parsed.friendListMode)
        assertEquals(listOf(920744482L), parsed.groupCodes)

        assertTrue(SettingsBackup.parse("""{"format":"wrong"}""").isFailure)
    }

    @Test fun attributionKeepsUpstreamCreditAndRequiredNotice() {
        assertEquals("Autoqqpet Next", io.github.juwanhwang.autoqqpet.ui.Attribution.APP_NAME)
        assertEquals("Juwan Hwang", io.github.juwanhwang.autoqqpet.ui.Attribution.ORIGINAL_AUTHOR)
        assertEquals("https://github.com/Juwan-Hwang/Autoqqpet", io.github.juwanhwang.autoqqpet.ui.Attribution.UPSTREAM_URL)
        assertEquals("https://github.com/De4869/Autoqqpet-Next", io.github.juwanhwang.autoqqpet.ui.Attribution.PROJECT_URL)
        assertTrue(io.github.juwanhwang.autoqqpet.ui.Attribution.REQUIRED_NOTICE.startsWith("Required Notice:"))
        assertTrue(io.github.juwanhwang.autoqqpet.ui.Attribution.REQUIRED_NOTICE.contains("Juwan Hwang"))
    }

    @Test fun updateCheckerParsesReleaseAndComparesVersions() {
        val json = """
        {
          "tag_name": "v2.4.0",
          "name": "Autoqqpet Next v2.4.0",
          "body": "- 修复问题\n- 优化群友互动",
          "html_url": "https://github.com/De4869/Autoqqpet-Next/releases/tag/v2.4.0",
          "assets": [
            {"name": "autoqqpet-next-v2.4.0-debug.apk", "browser_download_url": "https://example.com/debug.apk"},
            {"name": "autoqqpet-next-v2.4.0-release.apk", "browser_download_url": "https://example.com/release.apk"}
          ]
        }
        """.trimIndent()
        val rel = io.github.juwanhwang.autoqqpet.ui.UpdateChecker.parseRelease(json)
        assertNotNull(rel)
        assertEquals("v2.4.0", rel!!.tagName)
        assertEquals("https://example.com/release.apk", rel.downloadUrl)

        assertTrue(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.isNewer("v2.3.1", "2.3.0"))
        assertTrue(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.isNewer("v2.10.0", "2.3.0"))
        assertTrue(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.isNewer("v3.0.0", "2.9.9"))
        assertFalse(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.isNewer("v2.3.0", "2.3.0"))
        assertFalse(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.isNewer("v2.2.9", "2.3.0"))

        assertEquals(
            "v2.3.2",
            io.github.juwanhwang.autoqqpet.ui.UpdateChecker.parseTagFromRedirect(
                "https://github.com/De4869/Autoqqpet-Next/releases/tag/v2.3.2?foo=1",
            ),
        )
        assertNull(
            io.github.juwanhwang.autoqqpet.ui.UpdateChecker.parseTagFromRedirect(
                "https://github.com/De4869/Autoqqpet-Next/releases",
            ),
        )
        assertFalse(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.shouldMarkChecked(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.Outcome.Failed("timeout")))
        assertTrue(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.shouldMarkChecked(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.Outcome.UpToDate("v2.3.1")))
        assertTrue(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.shouldMarkChecked(io.github.juwanhwang.autoqqpet.ui.UpdateChecker.Outcome.NoReleaseYet))
    }
}
