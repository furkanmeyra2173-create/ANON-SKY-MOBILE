# ANON SKY Mobile

**ANON SKY — ORBIT CORE** is a native Android, voice-first AI control center.

## Current milestone: Gemini AI Core v0.5.0

- Native Kotlin + Jetpack Compose control-center UI.
- Multilingual speech capture using the Android speech recognition provider.
- Multilingual text-to-speech with a queued response while TTS initializes.
- Firebase AI Logic integration using the Gemini Developer API.
- Gemini 4 Hydrogen structured reasoning output: spoken reply, intent, and a bounded task proposal.
- Local policy validation: only a fixed action vocabulary is accepted; every proposed device action is marked as requiring confirmation.
- Bounded in-memory conversation context (recent turns only).
- Root capability probe and user-enabled AccessibilityService foundation.
- GitHub Actions debug APK build.

## AI provider setup

The AI code is integrated, but a Firebase project is required before live Gemini requests can run.

1. Create or select a Firebase project.
2. Register an Android app with package name `com.anon.sky`.
3. In Firebase Console, open **AI Services → AI Logic → Get started**.
4. Select **Gemini Developer API**. The current default model is `gemini-4-hydrogen`.
5. Download the Android `google-services.json` configuration file.
6. Place it at `app/google-services.json` for local builds. Do not commit private project configuration or debug tokens to a public repository.
7. For GitHub Actions, add a repository Actions secret named `GOOGLE_SERVICES_JSON_BASE64` containing the Base64-encoded contents of that file. The workflow restores it only during the build.

Firebase AI Logic uses Google's managed proxy; no Gemini API key is embedded in the APK. The Gemini Developer API has a no-cost starting tier, but quotas, model availability, and terms can change.

### App Check

Firebase AI Logic requires App Check. Debug builds use the App Check debug provider. On first launch, retrieve the generated debug token from Android logs and register it in Firebase Console under **Security → App Check → Apps → Manage debug tokens**. Never publish that token. Release builds use Play Integrity; production distribution requires the Android app to be correctly registered and Play Integrity to be configured.

## Security and execution boundaries

- The reasoning engine produces a proposal; it does not execute device actions.
- The accepted action vocabulary is allowlisted and bounded to six steps.
- The app locally overrides model risk labels and marks every proposed action as requiring a separate confirmation stage.
- Unknown action types are rejected.
- The model must not plan bypasses of Android security, parental controls, authentication, payment safeguards, or access restrictions.
- Root checks run only after the user taps the diagnostic action.
- Accessibility access must be enabled manually by the device owner in Android Settings.
- API secrets and App Check debug tokens must never be embedded in the APK or committed to the repository.

## Build

GitHub Actions builds a debug APK on pushes to `main` and on pull requests.

To build locally with JDK 17 and Gradle 8.13:

```bash
gradle --no-daemon :app:assembleDebug
```

Output:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Next milestones

1. Confirm Firebase configuration and live model requests.
2. Add a confirmation screen and a typed action-execution interface.
3. Implement scoped Android actions through AccessibilityService and Root adapters.
4. Add post-action verification, cancellation, timeout, and recovery.
5. Add task history and privacy controls.
6. Harden App Check, permissions, model configuration, and release builds.

This is an active development build. It is not yet a fully autonomous phone controller.
