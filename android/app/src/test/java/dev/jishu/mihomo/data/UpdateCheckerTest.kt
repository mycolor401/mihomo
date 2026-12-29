package dev.jishu.mihomo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 更新检查的网页兜底：releases/latest 跟随重定向后地址形如
 * https://github.com/<owner>/<repo>/releases/tag/<tag>，要把 tag 解析出来。
 */
class UpdateCheckerTest {

    @Test
    fun parseTagFromRedirectUrl() {
        assertEquals(
            "v2.0.31-android",
            UpdateChecker.tagFromReleaseUrl("https://github.com/mycolor401/mihomo/releases/tag/v2.0.31-android"),
        )
    }

    @Test
    fun parseTagWithQueryAndTrailingSlash() {
        assertEquals(
            "v2.0.31-android",
            UpdateChecker.tagFromReleaseUrl("https://github.com/mycolor401/mihomo/releases/tag/v2.0.31-android/?from=latest"),
        )
    }

    @Test
    fun rejectNonReleaseUrl() {
        assertNull(UpdateChecker.tagFromReleaseUrl("https://github.com/mycolor401/mihomo/releases"))
        assertNull(UpdateChecker.tagFromReleaseUrl("https://github.com/mycolor401/mihomo/releases/tag/"))
        assertNull(UpdateChecker.tagFromReleaseUrl("https://github.com/mycolor401/mihomo/releases/tag/not-a-version"))
    }
}
