package com.example.myapplication

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.hamcrest.Matchers.anyOf
import org.junit.Test
import java.io.File

class SettingsDialogTest {
    @Test
    fun homeSettingsCanApplyEnglishAndNight() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE)
        val english = preferences.getBoolean("english", false)
        val night = preferences.getBoolean("night", false)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                onView(anyOf(withText("设置"), withText("Settings"))).perform(click())
                onView(withText("English")).inRoot(isDialog()).perform(click())
                onView(anyOf(withText("黑夜"), withText("Night"))).inRoot(isDialog()).perform(click())
                onView(anyOf(withText("确定"), withText("OK"))).inRoot(isDialog()).perform(click())
                scenario.recreate()
                onView(withText("Settings")).check(matches(isDisplayed())).perform(click())
                onView(withText("Night")).inRoot(isDialog()).check(matches(isChecked()))
            }
        } finally {
            preferences.edit().putBoolean("english", english).putBoolean("night", night).commit()
        }
    }

    @Test
    fun readerSettingsShowsAppearanceAndPageOptions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val file = File.createTempFile("settings-test-", ".pdf", context.cacheDir)
        try {
            PDDocument().use { document ->
                document.addPage(PDPage())
                document.save(file)
            }
            val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.fromFile(file))
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                val tools = anyOf(withText("工具 ▾"), withText("Tools ▾"))
                val deadline = android.os.SystemClock.uptimeMillis() + 5_000
                var ready = false
                while (!ready && android.os.SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity { activity ->
                        ready = activity.findViewById<android.view.View>(android.R.id.content)
                            .findViewsWithTextCount("工具 ▾", "Tools ▾") > 0
                    }
                    if (!ready) Thread.sleep(50)
                }
                onView(tools).perform(click())
                onView(anyOf(withText("设置"), withText("Settings"))).perform(click())
                onView(withText("English")).inRoot(isDialog()).check(matches(isDisplayed()))
                onView(anyOf(withText("当前试卷"), withText("Current PDF"))).inRoot(isDialog())
                    .check(matches(isDisplayed()))
            }
        } finally {
            file.delete()
        }
    }

    private fun android.view.View.findViewsWithTextCount(vararg labels: String): Int {
        val views = ArrayList<android.view.View>()
        for (label in labels) findViewsWithText(views, label, android.view.View.FIND_VIEWS_WITH_TEXT)
        return views.size
    }
}
