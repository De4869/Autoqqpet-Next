package io.github.juwanhwang.autoqqpet.pet.service

import io.github.juwanhwang.autoqqpet.net.Commands
import io.github.juwanhwang.autoqqpet.net.ProtoBuf
import io.github.juwanhwang.autoqqpet.net.pb
import io.github.juwanhwang.autoqqpet.pet.ItemStack
import io.github.juwanhwang.autoqqpet.pet.parse.Parsers
import kotlin.random.Random

/**
 * 任务道具族（经 pet_play.apk 反编译核实 0x9d9e Lu5/y0; / Lo5/b;）：
 * `msg(4)` 的三项分别是 `{1:族id(356/357), 2:具体SKU itemId, 3:使用数量(1)}`；
 * 此前误把 `msg(4).f2` 当成场景枚举 1/2，在账号未持有该 SKU 或当前任务禁用时会被拒 code=135108。
 */
object ItemFamily {
    /** 学习加成（高钙奶/咕噜酸奶…），每杯 +1 属性、提高 A+ 概率；每趟学习限 1 杯（135109）。 */
    const val STUDY = 356L
    /** 打工加成（元气美式/波波奶茶…），每杯 +金币、提高打工表现。 */
    const val WORK = 357L
    /** 兼容旧调用的默认 SKU id 兜底（优先使用 0x975f / 0x9bd5 实读到的 itemId）。 */
    fun fallbackItemId(family: Long): Long = if (family == STUDY) 2L else 1L
}

class ItemApi(private val s: PetSession) {

    /** 0x9bd5：按族查商品与持有量 `{1:族id, 2:petId}`。 */
    fun inventory(family: Long): List<ItemStack> = Parsers.itemInventory(
        s.read(Commands.ITEM_INVENTORY, pb { num(1, family); str(2, s.ensurePetId()) }),
    )

    /**
     * 0x9d9e：使用 `{1:petId, 2:storyId, 3:族id, 4:{1:族id,2:SKU itemId,3:1}, 5:trace}`。
     * 回包是效果描述（如「金币 +500」）；学习重复喝会拒 135109。
     */
    fun use(family: Long, storyId: String, itemId: Long = ItemFamily.fallbackItemId(family)): String =
        Parsers.describe(s.write(Commands.ITEM_USE) { pb {
            str(1, s.ensurePetId()); str(2, storyId); num(3, family)
            msg(4) { num(1, family); num(2, if (itemId > 0) itemId else ItemFamily.fallbackItemId(family)); num(3, 1) }
            str(5, "${System.currentTimeMillis()}_${Random.nextInt(100_000, 10_000_000)}")
        } })

    /** 0x9e9c：每日免费学习道具（调用即领，幂等），回包是福利列表。 */
    fun claimDaily(): String = Parsers.describe(s.write(Commands.DAILY_ITEM) { pb { str(1, s.ensurePetId()) } })
}
