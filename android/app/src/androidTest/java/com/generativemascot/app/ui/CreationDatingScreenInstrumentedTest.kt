package com.generativemascot.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.CompositionLocalProvider
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.generativemascot.app.MainActivity
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class CreationDatingScreenInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    @Test fun greetingSitsBelowHeaderAndReferenceCanBeRemoved() {
        val context = instrumentation.targetContext
        val reference = File(context.cacheDir, "dating-screen-fixture.png")
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.CYAN)
        reference.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
                ) {
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(reference)))
                }
            }
        }
        val greeting = "Привет! Я твой бронированный шутник с боевым настроем. Готов к новым приключениям. Куда идём, герой?"
        val requests = java.util.concurrent.atomic.AtomicInteger()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                            CharacterCreationFlow(onClose = {}, onFinish = { false }, greetingRequest = { requests.incrementAndGet(); greeting })
                        }
                    }
                }
                SystemClock.sleep(900)
                capture("dating-polish-screen.png")
                val upload = awaitNode { it.text?.toString() == "Загрузить реф" }
                assertTrue(awaitNode { it.text?.toString() in creationOpeningLines }.bounds().top > upload.bounds().bottom)
                assertTrue("First view must not request a greeting", requests.get() == 0)
                click(upload)
                click(awaitNode { it.text?.toString() == "Выбрать изображение" })
                val remove = awaitNode { it.hasAction("Удалить референс") }
                assertTrue(awaitNode { it.text?.toString() in creationOpeningLines }.bounds().top > remove.bounds().bottom)
                capture("dating-polish-reference.png")
                click(remove)
                awaitNode { it.text?.toString() == "Загрузить реф" }

                if (findNode { it.text?.toString() == "воинственный" } == null) {
                    for (attempt in 0 until 10) {
                        if (findNode { it.hasAction("Воинственный") } != null) break
                        val display = requireNotNull(automation.rootInActiveWindow).bounds()
                        val y = display.top + (display.height() * .71f).toInt()
                        val start = display.left + (display.width() * .86f).toInt()
                        val end = display.left + (display.width() * .28f).toInt()
                        automation.executeShellCommand("input swipe $start $y $end $y 330").use {
                            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
                        }
                        SystemClock.sleep(260)
                    }
                    click(awaitNode { it.hasAction("Воинственный") })
                }
                awaitNode { it.text?.toString() == "воинственный" }
                awaitNode { it.hasAction("Убрать Воинственный") }
                awaitNode { it.text?.toString() == "СОЗДАТЬ" }
                capture("dating-polish-screen.png")
            }
        } finally {
            reference.delete()
        }
    }

    private fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && predicate(node)) return node
            for (index in 0 until node.childCount) {
                val match = node.getChild(index)?.let(::find)
                if (match != null) return match
            }
            return null
        }
        return automation.rootInActiveWindow?.let(::find)
    }

    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val until = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < until) {
            findNode(predicate)?.let { return it }
            SystemClock.sleep(100)
        }
        error("Expected dating screen element was not displayed")
    }

    private fun AccessibilityNodeInfo.hasAction(label: String) = actionList.any { it.label?.toString() == label }
    private fun AccessibilityNodeInfo.bounds() = Rect().also(::getBoundsInScreen)

    private fun click(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            current = current.parent
        }
        error("Dating screen element could not be clicked")
    }

    private fun capture(name: String) {
        val screenshot = automation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
    }
}
