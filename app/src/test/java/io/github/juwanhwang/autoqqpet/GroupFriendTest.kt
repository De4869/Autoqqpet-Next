package io.github.juwanhwang.autoqqpet

import io.github.juwanhwang.autoqqpet.net.pb
import io.github.juwanhwang.autoqqpet.optimizer.RunnerConfig
import io.github.juwanhwang.autoqqpet.pet.FriendPolicy
import io.github.juwanhwang.autoqqpet.pet.PetGroup
import io.github.juwanhwang.autoqqpet.pet.parse.Parsers
import io.github.juwanhwang.autoqqpet.store.SettingKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupFriendTest {

    @Test fun parseGroupListPage() {
        val body = pb {
            msg(1) { num(1, 920744482L); str(2, "赛博修仙群"); num(3, 2291); num(4, 25); num(5, 1) }
            msg(1) { num(1, 100001L); str(2, ""); num(3, 50); num(4, 3); num(5, 0) }
            str(2, "cursor_next_1")
            num(3, 1)
        }
        val page = Parsers.groupListPage(body)
        assertEquals(2, page.items.size)
        assertEquals(920744482L, page.items[0].groupCode)
        assertEquals("赛博修仙群", page.items[0].groupName)
        assertEquals(2291, page.items[0].memberCount)
        assertEquals(25, page.items[0].petCount)
        assertTrue(page.items[0].authorized)

        assertEquals(100001L, page.items[1].groupCode)
        assertEquals("100001", page.items[1].groupName)
        assertFalse(page.items[1].authorized)

        assertEquals("cursor_next_1", page.cursor)
        assertTrue(page.hasMore)
    }

    @Test fun parseGroupMembersRichF6PreferredOverF3() {
        val body = pb {
            str(1, "宠物交流群")
            num(2, 2)
            // 精简 f3
            msg(3) {
                msg(1) { num(1, 111111L); str(2, "旧精简名") }
                msg(2) { str(1, "小宠"); str(8, "pet_compact_1") }
            }
            str(4, "cur_2")
            num(5, 1)
            // 富记录 f6（带战力与 .21 福袋）
            msg(6) {
                msg(1) { str(1, "橘猫"); str(8, "pet_rich_1") }
                msg(2) { num(1, 222222L); str(2, "群友甲") }
                msg(14) { num(3, 1500); num(4, 1680) }
                msg(21) { str(1, "6400-bag_abc_123") }
            }
            msg(6) {
                msg(1) { str(1, "柴犬"); str(5, "333333"); str(8, "pet_rich_2") }
                msg(14) { num(3, 900); num(4, 920) }
            }
        }
        val page = Parsers.groupMembersPage(body)
        assertEquals("宠物交流群", page.groupName)
        assertEquals(2, page.petCount)
        assertEquals("cur_2", page.cursor)
        assertTrue(page.hasMore)
        assertEquals(2, page.items.size)

        assertEquals("222222", page.items[0].uin)
        assertEquals("pet_rich_1", page.items[0].petId)
        assertEquals("群友甲", page.items[0].nick)
        assertEquals(1500L, page.items[0].powerF3)
        assertEquals(1680L, page.items[0].powerF4)
        assertEquals("6400-bag_abc_123", page.items[0].bagId)

        assertEquals("333333", page.items[1].uin)
        assertEquals("pet_rich_2", page.items[1].petId)
        assertEquals("柴犬", page.items[1].nick)
        assertEquals("", page.items[1].bagId)
    }

    @Test fun parseGroupMembersCompactF3Fallback() {
        val body = pb {
            str(1, "精简群")
            num(2, 1)
            msg(3) {
                msg(1) { num(1, 555666L); str(2, "群友乙") }
                msg(2) { str(1, "布偶"); str(8, "pet_f3_only") }
            }
            num(5, 0)
        }
        val page = Parsers.groupMembersPage(body)
        assertEquals("精简群", page.groupName)
        assertEquals(1, page.petCount)
        assertFalse(page.hasMore)
        assertEquals(1, page.items.size)
        assertEquals("555666", page.items[0].uin)
        assertEquals("pet_f3_only", page.items[0].petId)
        assertEquals("群友乙", page.items[0].nick)
        assertEquals(0L, page.items[0].powerF4)
    }

    @Test fun encodeAndDecodeGroupsRoundTrip() {
        val input = listOf(
            PetGroup(groupCode = 123456L, groupName = "修仙~群⋄一号", petCount = 18),
            PetGroup(groupCode = 987654L, groupName = " ", petCount = 5),
        )
        val encoded = FriendPolicy.encodeGroups(input)
        val decoded = FriendPolicy.decodeGroups(encoded)
        assertEquals(2, decoded.size)
        assertEquals(123456L, decoded[0].groupCode)
        assertEquals("修仙群一号", decoded[0].groupName)
        assertEquals(18, decoded[0].petCount)
        assertEquals(987654L, decoded[1].groupCode)
        assertEquals("987654", decoded[1].groupName)
        assertEquals(5, decoded[1].petCount)

        assertTrue(FriendPolicy.decodeGroups("").isEmpty())
        assertTrue(FriendPolicy.decodeGroups("bad~0⋄zero⋄1").isEmpty())
    }

    @Test fun groupFeatureDefaultsAreSafeOff() {
        val cfg = RunnerConfig()
        assertFalse("群友互动总开关必须默认关闭", cfg.groupOn)
        assertTrue(cfg.groupPokeOn)
        assertTrue(cfg.groupPkOn)
        assertTrue(cfg.groupCoinBagOn)
        assertFalse(cfg.groupCareOn)
        assertFalse(cfg.groupHireOn)
        assertEquals(SettingKeys.GROUP_POKE_MAX.default as Int, cfg.groupPokeMaxPerDay)
        assertTrue(cfg.groupPokeMaxPerDay in 1..200)
    }
}
