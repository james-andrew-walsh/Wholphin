package com.github.damontecres.wholphin.ui.nav

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.github.damontecres.wholphin.data.model.DiskStats
import com.github.damontecres.wholphin.data.model.LibraryStats
import com.github.damontecres.wholphin.test.TestActivity
import com.github.damontecres.wholphin.ui.performClickEnter
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val GB = 1024L * 1024 * 1024
private const val TB = 1024 * GB
private const val STORAGE = "storage"
private const val SEARCH = "search"

@HiltAndroidTest
@Config(application = HiltTestApplication::class, sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class StorageNavItemTest {
    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val addActivityToRobolectricRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                super.starting(description)
                val appContext: Application = ApplicationProvider.getApplicationContext()
                val activityInfo =
                    ActivityInfo().apply {
                        name = TestActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 2)
    val composeTestRule = createAndroidComposeRule<TestActivity>()

    private var clicks = 0
    private val searchFocus = FocusRequester()

    private fun setContent(
        open: Boolean,
        disk: DiskStats? = DiskStats((3.51 * TB).toLong(), (4.96 * TB).toLong()),
    ) {
        composeTestRule.setContent {
            WholphinTheme {
                NavigationDrawerScopeImpl(open).apply {
                    Column {
                        StorageNavItem(
                            stats = LibraryStats(disk = disk),
                            onClick = { clicks++ },
                            selected = false,
                            drawerOpen = open,
                            modifier = Modifier.testTag(STORAGE),
                        )
                        IconNavItem(
                            text = "Search",
                            icon = Icons.Default.Search,
                            onClick = {},
                            selected = false,
                            drawerOpen = open,
                            modifier = Modifier.testTag(SEARCH).focusRequester(searchFocus),
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { searchFocus.requestFocus() }
        composeTestRule.waitForIdle()
    }

    private fun node(tag: String) = composeTestRule.onNodeWithTag(tag)

    @OptIn(ExperimentalTestApi::class)
    private fun SemanticsNodeInteraction.press(key: Key) {
        performKeyInput { pressKey(key) }
        composeTestRule.waitForIdle()
    }

    private fun overflows(text: String): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule
            .onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().let { it.hasVisualOverflow || it.isLineEllipsized(0) }
    }

    @Test
    fun `Up from Search reaches it, OK opens it and Down returns`() {
        setContent(open = true)
        node(SEARCH).assertIsFocused().press(Key.DirectionUp)
        node(STORAGE).assertIsFocused().performClickEnter()
        assertEquals(1, clicks)
        node(STORAGE).press(Key.DirectionDown)
        node(SEARCH).assertIsFocused()
    }

    @Test
    fun `it can be reached and opened with the drawer collapsed`() {
        setContent(open = false)
        node(SEARCH).assertIsFocused().press(Key.DirectionUp)
        node(STORAGE).assertIsFocused().performClickEnter()
        assertEquals(1, clicks)
    }

    @Test
    fun `it keeps the drawer's collapsed width`() {
        setContent(open = false)
        node(STORAGE).assertWidthIsEqualTo(CollapsedDrawerItemWidth)
    }

    @Test
    fun `both sizes fit on the line with the drawer open`() {
        setContent(open = true)
        node(STORAGE).assertWidthIsEqualTo(ExpandedDrawerItemWidth)
        assertFalse(overflows("3.51 TB free of 4.96 TB"))
    }

    @Test
    fun `longer sizes fit too`() {
        setContent(open = true, disk = DiskStats((747.38 * GB).toLong(), (14.55 * TB).toLong()))
        assertFalse(overflows("747.38 GB free of 14.55 TB"))
    }

    @Test
    fun `without the disk it still opens the page`() {
        setContent(open = true, disk = null)
        composeTestRule.onNodeWithText("Storage").assertExists()
        node(SEARCH).press(Key.DirectionUp)
        node(STORAGE).assertIsFocused().performClickEnter()
        assertEquals(1, clicks)
    }
}
