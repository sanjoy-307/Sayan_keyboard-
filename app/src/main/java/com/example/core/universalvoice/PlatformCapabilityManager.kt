package com.example.core.universalvoice

/**
 * Honestly evaluates what Android and the current host app allow.
 * Never claims direct interception of DRM-protected video, carrier phone calls,
 * or end-to-end encrypted third-party communication app audio.
 */
object PlatformCapabilityManager {

    private val encryptedMessagingPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.facebook.orca",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.viber.voip",
        "com.skype.raider"
    )

    private val meetingPackages = setOf(
        "com.google.android.apps.meetings",
        "com.microsoft.teams",
        "us.zoom.videomeetings",
        "com.cisco.webex.meetings"
    )

    private val drmVideoPackages = setOf(
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus",
        "in.startv.hotstar",
        "com.google.android.youtube"
    )

    private val bankingHints = listOf("bank", "wallet", "pay", "bkash", "nagad", "rocket", "finance")

    fun evaluateCapability(
        scenario: UniversalVoiceScenario,
        hostPackageName: String = "",
        isPasswordProtected: Boolean = false,
        hasMicPermission: Boolean = true,
        isInPhoneCall: Boolean = false,
        isCloudAiPermitted: Boolean = true
    ): CapabilityAssessment {
        val pkg = hostPackageName.lowercase()

        if (isPasswordProtected) {
            return CapabilityAssessment(
                level = AudioCaptureCapability.HOST_RESTRICTED,
                headline = "Protected Password Field",
                detail = "External translation and voice insertion are strictly blocked in password/secure fields.",
                recommendedAlternative = "Switch to a regular text field to use Live Translate."
            )
        }

        if (bankingHints.any { it in pkg }) {
            return CapabilityAssessment(
                level = AudioCaptureCapability.HOST_RESTRICTED,
                headline = "Host App Security Restriction",
                detail = "Sensitive banking/payment apps are isolated from cloud translation to protect financial data.",
                recommendedAlternative = "Use offline transliteration or copy non-sensitive text into Sayan Studio."
            )
        }

        if (!hasMicPermission && scenario != UniversalVoiceScenario.SUBTITLE_TEXT && scenario != UniversalVoiceScenario.CAMERA_CONVERSATION) {
            return CapabilityAssessment(
                level = AudioCaptureCapability.ALTERNATIVE_MODE,
                headline = "Microphone Permission Needed",
                detail = "Voice capture is paused until you grant RECORD_AUDIO permission.",
                recommendedAlternative = "Grant Microphone access when starting a session, or use Subtitle / Text mode."
            )
        }

        if (scenario == UniversalVoiceScenario.PHONE_CALL || isInPhoneCall) {
            return CapabilityAssessment(
                level = AudioCaptureCapability.HOST_RESTRICTED,
                headline = "Direct Call Translation Unavailable",
                detail = "Android and carrier security policies block direct call-audio interception by keyboards.",
                recommendedAlternative = "Use speakerphone + mic on a secondary device, or typed Voice → Translate → Insert."
            )
        }

        return when (scenario) {
            UniversalVoiceScenario.MOVIE_VIDEO -> {
                if (pkg in drmVideoPackages) {
                    CapabilityAssessment(
                        level = AudioCaptureCapability.HOST_RESTRICTED,
                        headline = "DRM Media Audio Protected",
                        detail = "DRM-protected video streams block direct internal audio capture.",
                        recommendedAlternative = "Use Subtitle Only mode or room microphone/speaker translation."
                    )
                } else {
                    CapabilityAssessment(
                        level = AudioCaptureCapability.ALTERNATIVE_MODE,
                        headline = "Speaker/Mic & Subtitle Mode",
                        detail = "Android keyboards cannot intercept arbitrary app playback audio directly.",
                        recommendedAlternative = "Use speaker-to-mic listening, Subtitle / Text input, or Translated Voice output."
                    )
                }
            }

            UniversalVoiceScenario.MEETING -> {
                val label = if (pkg in meetingPackages) "Meeting App Detected" else "Meeting Translation Ready"
                CapabilityAssessment(
                    level = AudioCaptureCapability.ALTERNATIVE_MODE,
                    headline = "$label (Mic + Speaker Labels)",
                    detail = "Uses explicit user-started microphone translation rather than hidden call interception.",
                    recommendedAlternative = "Enable speaker labels, live subtitles, and optional end-of-session summary."
                )
            }

            UniversalVoiceScenario.SUPPORTED_APP -> {
                when {
                    pkg in encryptedMessagingPackages -> CapabilityAssessment(
                        level = AudioCaptureCapability.ALTERNATIVE_MODE,
                        headline = "Encrypted App — Supported Text & Mic Workflow",
                        detail = "Direct encrypted call/audio interception is blocked by the host app.",
                        recommendedAlternative = "Use Voice → Translate → Insert, clipboard text translate, or live subtitle overlay."
                    )
                    else -> CapabilityAssessment(
                        level = AudioCaptureCapability.ALTERNATIVE_MODE,
                        headline = "Messaging & Text Translation Ready",
                        detail = "Supports WhatsApp, Messenger, Telegram, SMS, Gmail, and Chrome via keyboard & mic workflows.",
                        recommendedAlternative = "Use Speak → Translate → Insert or Translate Typed Text."
                    )
                }
            }

            UniversalVoiceScenario.CAMERA_CONVERSATION -> CapabilityAssessment(
                level = AudioCaptureCapability.DIRECT_AVAILABLE,
                headline = "Camera / Image OCR Translation Available",
                detail = "Use the existing Sayan Vision OCR & PDF Lab with Android's zero-permission Photo Picker.",
                recommendedAlternative = "Open AI Lab → Vision OCR & PDF to translate signs, menus, or screenshots."
            )

            UniversalVoiceScenario.CONVERSATION,
            UniversalVoiceScenario.LIVE_SPEECH,
            UniversalVoiceScenario.PRESENTATION,
            UniversalVoiceScenario.SUBTITLE_TEXT -> {
                if (!isCloudAiPermitted) {
                    CapabilityAssessment(
                        level = AudioCaptureCapability.ALTERNATIVE_MODE,
                        headline = "Offline / Private Translation Mode",
                        detail = "Cloud AI is disabled by your privacy settings or operating mode (Incognito / Private / Child Safe).",
                        recommendedAlternative = "Bangla ↔ Banglish runs fully on-device. Other pairs require Cloud AI enabled."
                    )
                } else {
                    CapabilityAssessment(
                        level = AudioCaptureCapability.DIRECT_AVAILABLE,
                        headline = "Direct Turn-Based Translation Available",
                        detail = "Active only while you run a session. No background or silent microphone capture.",
                        recommendedAlternative = "Tap Listen to translate speech, or type text directly."
                    )
                }
            }
        }
    }
}
