package com.yeonsik.ingestion.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.pricetrace.receiptocr.soma.*
import org.junit.Rule
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.util.UUID
import javax.imageio.ImageIO

/** Exercise the actual shared Compose panel without a desktop window, network or saved account. */
class SomaAccountUiTest {
    @get:Rule val compose = createComposeRule()

    private fun show(width: Int, height: Int, fontScale: Float = 1f, dark: Boolean = false) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val account = remember { SomaAccount.create(scope, InMemoryVault(), UUID.randomUUID().toString()) }
            val state by account.state.collectAsState()
            CompositionLocalProvider(
                LocalDensity provides Density(1f, fontScale),
                LocalParseAccount provides account,
            ) {
                MaterialTheme(colorScheme = if (dark) OcrSemanticTokens.dark else OcrSemanticTokens.light) {
                    Box(Modifier.requiredSize(width.dp, height.dp).testTag("viewport")) {
                        if (state.page == AccountPage.WORKSPACE) AccountEntry()
                        else AccountPanel(account, desktop = width >= 600)
                    }
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("soma-identifier").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun signInGuestHelpAndErrorAcrossScreenChanges() {
        show(390, 740)
        compose.onNodeWithText("SOMA 로그인").assertIsDisplayed()
        compose.onNodeWithTag("soma-identifier").assertIsDisplayed()
        compose.onNodeWithTag("soma-password").assertIsDisplayed()
        compose.onNodeWithTag("soma-guest").assertIsDisplayed()
        capture("phone-light")
        compose.onNodeWithTag("soma-identifier").performTextInput("!")
        compose.onNodeWithTag("soma-submit").performClick()
        compose.onNodeWithText("이메일 주소 또는 4~32자 아이디를 확인하세요.").assertIsDisplayed()
        compose.onNodeWithTag("soma-help").performScrollTo().performClick()
        compose.onNodeWithText("어떤 정보로 로그인하나요?").assertExists()
        compose.onNodeWithTag("soma-guest").performScrollTo().performClick()
        compose.onNodeWithTag("settings-soma-account").assertIsDisplayed().performClick()
        compose.onNodeWithText("이메일 주소 또는 4~32자 아이디를 확인하세요.").assertDoesNotExist()
        assertEmptyInput("soma-identifier")
    }

    @Test fun desktopStartsWithKeyboardFocusAndCloseLeavesNoSecret() {
        show(970, 715)
        compose.onNodeWithTag("soma-identifier").assertIsFocused()
        capture("desktop-light")
        compose.onNodeWithTag("soma-password").performTextInput("synthetic")
        compose.onNodeWithTag("soma-close").performClick()
        compose.onNodeWithTag("settings-soma-account").performClick()
        assertEmptyInput("soma-password")
    }

    @Test fun reducedHeightLargeTypeStillReachesGuestAndHelp() {
        show(340, 480, 1.35f, dark = true)
        compose.onNodeWithTag("soma-identifier").assertExists()
        compose.onNodeWithTag("soma-submit").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("soma-guest").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("soma-help").performScrollTo().assertIsDisplayed()
        capture("small-large-type")
        compose.onNodeWithTag("soma-close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("settings-soma-account").assertIsDisplayed()
    }

    @Test fun darkPhoneKeepsBothExitsAvailable() {
        show(360, 740, dark = true)
        compose.onNodeWithTag("soma-guest").assertIsDisplayed()
        compose.onNodeWithTag("soma-close").assertIsDisplayed()
        capture("phone-dark")
    }

    private fun assertEmptyInput(tag: String) {
        // Placeholder copy is not part of the editable value.
        compose.onNodeWithTag(tag).assert(SemanticsMatcher.expectValue(
            SemanticsProperties.EditableText, AnnotatedString(""),
        ))
    }

    private fun capture(name: String) {
        if (System.getenv("PARSE_UI_CAPTURE") != "1") return
        val bmp = compose.onNodeWithTag("viewport").captureToImage()
        val pixels = bmp.toPixelMap()
        val image = BufferedImage(bmp.width, bmp.height, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until bmp.width) for (y in 0 until bmp.height) {
            image.setRGB(x, y, pixels[x, y].toArgb())
        }
        val directory = File("build/reports/account-ui").apply { mkdirs() }
        ImageIO.write(image, "png", File(directory, "$name.png"))
    }
}
