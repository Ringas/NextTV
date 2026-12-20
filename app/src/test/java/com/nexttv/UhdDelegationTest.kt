import com.nexttv.core.tv.UhdBlankGuard
import com.nexttv.core.tv.isUhdVideo
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 4K 判定现在只有 [isUhdVideo] 一处定义，其它入口都必须与它同口径。
 *
 * 这条测试存在的理由很具体：这段条件曾经在 6 个文件里各写一遍，黑屏守卫和
 * 渲染器对「4096×2160」的处理就是靠人手抄对齐的。任何一处再自己写条件，
 * 这里就会红。
 */
class UhdDelegationTest {
    private val samples = listOf(
        3840 to 2160, // 标准 4K
        4096 to 2160, // DCI 4K：只有宽超线
        1920 to 2160, // 竖屏/裁切：只有高超线
        7680 to 4320, // 8K
        1920 to 1080, // 常规高清
        2560 to 1440,
        0 to 0,
    )

    @Test
    fun blankGuardMatchesCanonicalRule() {
        samples.forEach { (w, h) ->
            assertEquals("isUhd($h,$w) 与 isUhdVideo($w,$h) 不一致", isUhdVideo(w, h), UhdBlankGuard.isUhd(h, w))
        }
    }

    @Test
    fun canonicalRuleTreatsAnyOversizedAxisAsUhd() {
        samples.forEach { (w, h) ->
            assertEquals("isUhdVideo($w,$h)", h >= 2160 || w >= 3840, isUhdVideo(w, h))
        }
    }
}