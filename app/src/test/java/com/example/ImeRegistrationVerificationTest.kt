package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodInfo
import androidx.test.core.app.ApplicationProvider
import com.example.ime.LipiInputMethodService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImeRegistrationVerificationTest {

    @Test
    fun `manifest declares valid system IME service metadata and settings activity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val imeIntent = Intent("android.view.InputMethod").apply {
            setPackage(context.packageName)
        }
        @Suppress("DEPRECATION")
        val services = pm.queryIntentServices(imeIntent, PackageManager.GET_META_DATA)
        assertTrue("Expected Sayan Keyboard IME service to resolve via android.view.InputMethod", services.isNotEmpty())

        val resolveInfo = services.firstOrNull { it.serviceInfo.name == LipiInputMethodService::class.java.name }
        assertNotNull("Expected LipiInputMethodService in IME query results", resolveInfo)

        val si = resolveInfo!!.serviceInfo
        assertTrue("IME service must be exported", si.exported)
        assertEquals("android.permission.BIND_INPUT_METHOD", si.permission)
        assertNotNull("IME service must expose android.view.im meta-data", si.metaData)
        val methodResId = si.metaData.getInt("android.view.im", 0)
        assertTrue("android.view.im must reference @xml/method", methodResId != 0)
        assertEquals("Sayan Keyboard", si.loadLabel(pm).toString())

        // Verify Android InputMethodInfo parses @xml/method cleanly with all 5 subtypes
        val imi = InputMethodInfo(context, resolveInfo)
        assertEquals("com.example.MainActivity", imi.settingsActivity)
        assertEquals(5, imi.subtypeCount)

        val extras = (0 until imi.subtypeCount).map { imi.getSubtypeAt(it).extraValue }
        assertTrue(extras.containsAll(listOf("en_qwerty", "bn_phonetic", "banglish", "hi_devanagari", "ar_standard")))

        // Verify Banglish subtype uses a standard locale + BCP-47 languageTag for broad OEM compatibility
        val banglishSubtype = (0 until imi.subtypeCount).map { imi.getSubtypeAt(it) }
            .first { it.extraValue == "banglish" }
        assertEquals("bn_BD", banglishSubtype.locale)
        assertEquals("bn-Latn-BD", banglishSubtype.languageTag)
        assertTrue(banglishSubtype.isAsciiCapable)

        // Verify settingsActivity resolves and is exported so Android Settings can launch it
        val settingsIntent = Intent().setClassName(context.packageName, imi.settingsActivity!!)
        val actInfo = pm.resolveActivity(settingsIntent, 0)
        assertNotNull("settingsActivity must resolve", actInfo)
        assertTrue("settingsActivity must be exported", actInfo!!.activityInfo.exported)
    }

    @Test
    fun `ime service lifecycle handles start finish and landscape mode cleanly`() {
        val controller = Robolectric.buildService(LipiInputMethodService::class.java).create()
        val service = controller.get()

        assertFalse("Fullscreen extract mode should be disabled for modern phone UX", service.onEvaluateFullscreenMode())

        val editorInfo = EditorInfo().apply {
            packageName = "com.whatsapp"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
        }

        // Simulate repeated host start/finish cycles (no crash, no stale crash state)
        repeat(5) {
            service.onStartInput(editorInfo, restarting = false)
            service.onStartInput(editorInfo, restarting = true)
            service.onFinishInput()
        }

        controller.destroy()
    }

    @Test
    fun `method xml resource declares supportsSwitchingToNextInputMethod and valid subtype labels`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parser = context.resources.getXml(R.xml.method)
        var foundRoot = false
        var supportsSwitch = false
        var subtypeCount = 0

        var event = parser.eventType
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                when (parser.name) {
                    "input-method" -> {
                        foundRoot = true
                        supportsSwitch = parser.getAttributeBooleanValue(
                            "http://schemas.android.com/apk/res/android",
                            "supportsSwitchingToNextInputMethod",
                            false
                        )
                    }
                    "subtype" -> {
                        subtypeCount++
                        val labelRes = parser.getAttributeResourceValue(
                            "http://schemas.android.com/apk/res/android",
                            "label",
                            0
                        )
                        assertTrue("Every subtype must have a string label resource", labelRes != 0)
                        assertTrue(context.getString(labelRes).isNotBlank())
                    }
                }
            }
            event = parser.next()
        }
        parser.close()

        assertTrue(foundRoot)
        assertTrue(supportsSwitch)
        assertEquals(5, subtypeCount)
    }
}
