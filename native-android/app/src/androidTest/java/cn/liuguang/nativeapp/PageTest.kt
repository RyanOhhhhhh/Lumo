package cn.liuguang.nativeapp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

class PageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun encryptedSessionSurvivesReopenAndCanBeCleared() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-session"
        val store = TokenStore(context, name)
        val token = "dummy-session-for-instrumentation"
        try {
            store.save(token)
            check(!File(context.noBackupFilesDir, name).readText().contains(token))
            assertEquals(token, TokenStore(context, name).read())
        } finally {
            store.clear()
        }
        check(store.read() == null)
    }

    @Test fun signInRefreshAndSwitchAccounts() {
        val screen = mutableStateOf<Screen>(Screen.SignIn())
        var refreshed = false
        compose.setContent {
            LumoTheme {
                LumoPage(screen.value, false, "0.19.1", {}, { user, password ->
                    assertEquals("sample", user)
                    assertEquals("test-only", password)
                    screen.value = Screen.Home(Member(1, "小林"), Totals(45, 83, 7), null)
                }, { refreshed = true }, { screen.value = Screen.SignIn() })
            }
        }
        compose.onNodeWithText("登录").assertIsNotEnabled()
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("sample")
        fields[1].performTextInput("test-only")
        compose.onNodeWithText("登录").performScrollTo().performClick()
        compose.onNodeWithText("你好，小林").assertExists()
        compose.onNodeWithText("83").assertExists()
        compose.onNodeWithText("刷新概览").performScrollTo().performClick()
        compose.runOnIdle { check(refreshed) }
        compose.onNodeWithText("退出登录").performScrollTo().performClick()
        compose.onNodeWithText("你好，小林").assertDoesNotExist()
        compose.onNodeWithText("登录").assertIsNotEnabled()
    }
}
