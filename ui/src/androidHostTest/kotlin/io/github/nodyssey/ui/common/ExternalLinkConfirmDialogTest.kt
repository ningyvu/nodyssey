package io.github.nodyssey.ui.common

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.plaza.designsys.theme.PlazaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class ExternalLinkConfirmDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val promoUrl = "https://vendor.example.com/cart.php?a=add&pid=12&aff=98765"

    @Test
    fun `copying the link puts the full url on the clipboard and dismisses without opening`() {
        var opened = false
        var dismissed = false
        composeRule.setContent {
            PlazaTheme {
                ExternalLinkConfirmDialog(
                    url = promoUrl,
                    onOpen = { opened = true },
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithText("vendor.example.com").assertIsDisplayed()
        composeRule.onNodeWithText(promoUrl).assertIsDisplayed()
        composeRule.onNodeWithText("复制链接").performClick()
        composeRule.waitForIdle()

        assertEquals(promoUrl, clipboardText())
        assertFalse(opened)
        assertTrue(dismissed)
    }

    @Test
    fun `confirming opens the link and cancelling does not`() {
        var opened = false
        var dismissed = false
        composeRule.setContent {
            PlazaTheme {
                ExternalLinkConfirmDialog(
                    url = promoUrl,
                    onOpen = { opened = true },
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithText("取消").performClick()
        assertFalse(opened)
        assertTrue(dismissed)

        composeRule.onNodeWithText("打开").performClick()
        assertTrue(opened)
    }

    private fun clipboardText(): String? {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        return clip?.getItemAt(0)?.text?.toString()
    }
}
