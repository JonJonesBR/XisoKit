package io.github.jonjonesbr.xisokit

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

/** A tela abre de verdade, com os dois caminhos principais prontos para uso. */
class MainScreenTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun opensWithBothActionsReady() {
        val activity = rule.activity
        rule.onNodeWithText(activity.getString(R.string.choose_folder)).assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText(activity.getString(R.string.open_image)).assertIsDisplayed().assertIsEnabled()
    }
}
