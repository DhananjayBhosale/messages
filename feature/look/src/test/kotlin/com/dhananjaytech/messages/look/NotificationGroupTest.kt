package com.dhananjaytech.messages.look

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Vibrator
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import com.dhananjaytech.messages.look.screen.DevGroup
import com.dhananjaytech.messages.model.AppGraph
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.nameOf
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.NotificationButton
import com.dhananjaytech.messages.model.settings.NotificationSettings
import com.dhananjaytech.messages.model.settings.ThemeMode
import com.dhananjaytech.messages.model.settings.Vibration
import com.dhananjaytech.messages.testing.intoView
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The group "Notifications" of Developer Settings: buttons, sounds and vibration. */
internal class NotificationGroupTest : Stage() {
    private val bell = "content://tones/bell"
    private val motor = shadowOf(RuntimeEnvironment.getApplication().getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)

    /** Android's list of sounds: the user takes [picks]. */
    private class Sounds : ActivityResultRegistryOwner {
        var picks: String? = null
        val asked = mutableListOf<Intent>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked += input as Intent
                val uri = picks?.let(Uri::parse) ?: input.uri(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI)
                @Suppress("UNCHECKED_CAST")
                dispatchResult(requestCode, ActivityResult(Activity.RESULT_OK, Intent().putExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, uri)) as O)
            }
        }
        @Suppress("DEPRECATION") fun Intent.uri(key: String): Uri? = getParcelableExtra(key)
    }
    private val sounds = Sounds()

    private fun open(graph: AppGraph) = show(graph) { CompositionLocalProvider(LocalActivityResultRegistryOwner provides sounds) { DeveloperOptionsScreen(graph, {}, {}) } }
    private fun tap(text: String) { rule.onAllNodesWithText(text).onLast().intoView().performClick(); rule.waitForIdle() }
    private val AppGraph.chosen get() = now.notifications
    private fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun onlyThreeNotificationButtons() {
        val g = graph()
        open(g)
        tap("Buttons")
        fun archive() = rule.onNode(hasText("Archive") and hasClickAction())
        archive().assertIsNotEnabled()
        rule.onNodeWithContentDescription("Remove Reply").performClick()
        rule.waitForIdle()
        archive().assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf(NotificationButton.COPY_CODE, NotificationButton.MARK_READ, NotificationButton.ARCHIVE), g.chosen.buttons)
        tap("Done")
        assertFalse(shown("Up to three buttons"))
    }

    @Test fun eachSoundIsSavedInItsPlaceAndDefaultTakesItBack() {
        val g = graph()
        open(g)
        val (first, second) = g.sims.sims.value.map { it.id.value to "Sound: ${g.sims.sims.value.nameOf(it.id)}" }
        sounds.picks = bell
        tap("Sound"); assertEquals(NotificationSettings(sound = bell), g.chosen)
        tap("Sound: OTP"); assertEquals(NotificationSettings(sound = bell, codeSound = bell), g.chosen)
        tap(second.second); assertEquals(mapOf(second.first to bell), g.chosen.simSounds)
        tap(first.second); assertEquals(setOf(first.first, second.first), g.chosen.simSounds.keys)
        // Android's list opens at the present choice, with "Default" and without "None".
        tap("Sound")
        with(sounds) {
            assertEquals(Uri.parse(bell), asked.last().uri(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI))
            assertTrue(asked.last().getBooleanExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false))
            assertFalse(asked.last().getBooleanExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true))
        }
        sounds.picks = null
        tap("Sound"); tap("Sound: OTP"); tap(first.second); tap(second.second)
        assertEquals(NotificationSettings(), g.chosen)
    }

    @Test fun oneSimHasNoSoundOfItsOwn() {
        val g = WithSims(graph(), 1)
        open(g)
        assertTrue(shown("Sound: OTP"))
        assertFalse(shown("Sound: ${g.sims.sims.value.nameOf(g.sims.sims.value.single().id)}"))
    }

    @Test fun aVibrationIsFeltAndSaved() {
        val g = graph()
        open(g)
        for ((row, key) in listOf("Vibration: Transactions" to CategoryId.MONEY, "Vibration: OTP" to CategoryId.OTP, "Vibration: Other messages" to CategoryId.ALL)) {
            // One choice: the tap closes the sheet, and the phone still vibrates.
            tap(row); tap("Long"); assertFalse(shown("Pulse"))
            assertEquals(Vibration.LONG, g.chosen.vibrations[key])
            assertArrayEquals(Vibration.LONG.pattern, motor.pattern)
            tap(row); tap("Off")
            assertEquals(Vibration.OFF, g.chosen.vibrations[key])
            assertTrue(motor.isCancelled)
            tap(row); rule.onAllNodesWithText("Default").onLast().performClick(); rule.waitForIdle()
            assertNull(g.chosen.vibrations[key])
        }
        assertEquals(NotificationSettings(), g.chosen)
    }

    @Test fun withoutVibrationNoPatternCanBeChosen() {
        val g = graph { it.copy(notifications = it.notifications.copy(vibrate = false)) }
        open(g)
        for (row in listOf("Vibration: Transactions", "Vibration: OTP", "Vibration: Other messages")) rule.onNodeWithText(row).intoView().assertIsNotEnabled()
        rule.onNodeWithText("Sound: OTP").intoView().assertIsEnabled()
    }

    @Test fun theGroupIsResetAloneAndCanBeTakenBack() {
        val own = NotificationSettings(vibrate = false, quietAtNight = true, buttons = emptyList(), sound = bell, codeSound = bell, simSounds = mapOf(1 to bell), vibrations = mapOf(CategoryId.OTP to Vibration.LONG))
        val g = graph { it.copy(notifications = own) }
        open(g)
        rule.onAllNodesWithText("Reset").onFirst().intoView().performClick(); rule.waitForIdle()
        assertEquals(NotificationSettings(vibrate = false, quietAtNight = true), g.chosen)
        rule.onNodeWithText("Undo").performClick(); rule.waitForIdle()
        assertEquals(own, g.chosen)
        assertTrue(DevGroup.NOTIFICATIONS.changed(AppSettings(notifications = own)))
    }

    // ---- Pictures

    private val used: (AppSettings) -> AppSettings = {
        it.copy(notifications = it.notifications.copy(sound = bell, simSounds = mapOf(2 to bell), vibrations = mapOf(CategoryId.MONEY to Vibration.LONG, CategoryId.OTP to Vibration.PULSE)))
    }
    private fun page(name: String, graph: AppGraph) { open(graph); rule.mainClock.advanceTimeBy(600); shoot(name) }

    @Test @Config(qualifiers = "w392dp-h1100dp-xhdpi") fun light() = page("notifications_light", graph())
    @Test @Config(qualifiers = "w392dp-h1100dp-xhdpi") fun dark() = page("notifications_dark", graph(still.copy(mode = ThemeMode.DARK), used))
    @Test @Config(qualifiers = "w392dp-h1100dp-xhdpi") fun oneSim() = page("notifications_one_sim", WithSims(graph(), 1))
    @Test @Config(qualifiers = "w360dp-h1700dp-xhdpi") fun big() = page("notifications_big", graph(still.copy(textScale = 2f), used))
    @Test @Config(qualifiers = "w392dp-h1100dp-xhdpi") fun noVibration() = page("notifications_no_vibration", graph { it.copy(notifications = it.notifications.copy(vibrate = false)) })
    @Test @Config(qualifiers = "ta-rIN-w360dp-h1100dp-xhdpi") fun tamil() = page("notifications_tamil", graph())
    @Test @Config(qualifiers = "w320dp-h1100dp-xhdpi") fun narrow() = page("notifications_narrow", graph(change = used))
    @Test @Config(qualifiers = "w320dp-h1700dp-xhdpi") fun narrowBig() = page("notifications_narrow_big", graph(still.copy(textScale = 2f), used))
    @Test fun buttons() { open(graph()); tap("Buttons"); shoot("sheet_buttons") }
    @Test fun buttonsBig() { open(graph(still.copy(textScale = 2f))); tap("Buttons"); shoot("sheet_buttons_big") }
    @Test fun vibration() { open(graph(change = used)); tap("Vibration: Transactions"); shoot("sheet_vibration") }
    @Test fun vibrationBig() { open(graph(still.copy(mode = ThemeMode.DARK, textScale = 2f), used)); tap("Vibration: OTP"); shoot("sheet_vibration_big") }
}
