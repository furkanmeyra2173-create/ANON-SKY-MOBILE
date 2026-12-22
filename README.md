# ANON SKY Mobile

**ANON SKY — ORBIT CORE** is a native Android, voice-first AI control center.

## Current milestone: Live task loop + runnable HTML Code Mode (v0.13.0)

- Adds a dedicated Code tab powered by the selected Gemini, OpenAI or Grok BYOK provider.
- Users choose a project folder through Android's Storage Access Framework; access is scoped to that folder and persisted by Android.
- Lists root-level files, reads a selected source file as optional AI context, and generates a complete source-file proposal.
- Generated code is shown in a preview and saved as a new file; existing files are never overwritten.
- Saved HTML files can be opened in an external browser from Code Mode.
- The AccessibilityService voice path now uses a bounded observe → plan one action → execute → inspect again loop, with a 12-turn limit and cancellation from ORBIT Stop.
- Screen observations include visible accessibility labels and safe editable-field metadata; editable contents and password fields are not read.
- For recognized language-specific coding requests (including HTML), the Coding Agent prepares the source artifact first; the visual task loop can then navigate a third-party editor/file manager and progressively enter the prepared filename or code into the focused non-sensitive field.
- The task loop can open apps, inspect visible controls, tap matched controls, enter requested content into the focused non-sensitive field, scroll and wait.
- Destructive/external/financial/security actions and credential fields remain blocked by local checks.
- This is not pixel-level computer vision: graphics-only controls, custom canvases, inaccessible app surfaces, and some file-manager/editor dialogs may not expose usable accessibility nodes. It is not guaranteed to operate every third-party app.

## Existing platform: BYOK multi-provider AI core

- Native Kotlin + Jetpack Compose control-center UI.
- Multilingual speech capture and text-to-speech using Android speech services.
- Three user-selectable AI providers: Gemini, OpenAI and Grok.
- Each provider has its own API key slot; users can save, test, replace or delete keys and switch providers at any time.
- API keys are encrypted at rest using AES-GCM with an Android Keystore key.
- Provider requests are sent directly from the device to the selected provider; no developer-owned AI key or backend is required.
- Structured task proposals pass through local safety validation. A clearly requested voice task can run ordinary reversible actions through the separate bounded AccessibilityService task loop.
- Root capability probe and user-enabled AccessibilityService foundation.
- GitHub Actions debug APK build.

## Configure an AI provider

Open **Settings → AI Provider Settings**, select Gemini, OpenAI or Grok, enter that provider's API key, save it, and run the connection test. The active provider is used for subsequent voice requests. Each provider key is stored separately on the device.

Provider credentials and usage are managed by the user:
- Gemini: https://aistudio.google.com/api-keys
- OpenAI: https://platform.openai.com/api-keys
- Grok: https://console.x.ai/

API usage is billed or quota-limited by the provider under the user's own account. A ChatGPT subscription does not include OpenAI API usage credits. Users should set provider-side spending limits where available and monitor usage.

## Key security

- Keys are not hard-coded into the APK, source code, GitHub repository, or a shared backend.
- Keys are encrypted at rest with Android Keystore AES-GCM.
- The app must decrypt a key in memory to make an API request. A compromised or rooted device, malicious accessibility service, runtime instrumentation, or modified app can potentially expose a key. BYOK reduces developer costs but cannot make a client-side secret perfectly unextractable.
- Users can delete or rotate a key at any time.
- Never ask users to send their API keys to support or paste them into public issue trackers.

## Security and execution boundaries

- The reasoning engine produces a proposal; it does not execute device actions.
- The accepted action vocabulary is allowlisted and bounded to six steps.
- The app locally overrides model risk labels. Explicit task-scoped voice requests authorize ordinary reversible navigation and focused non-sensitive text entry; destructive or high-impact actions are not authorized.
- Unknown action types are rejected.
- The model must not plan bypasses of Android security, parental controls, authentication, payment safeguards, or access restrictions.
- Root checks run only after the user taps the diagnostic action.
- Accessibility access must be enabled manually by the device owner in Android Settings.

## Build

GitHub Actions builds a debug APK on pushes to `main` and on pull requests.

To build locally with JDK 17 and Gradle 8.13:

```bash
gradle --no-daemon :app:assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`

## Next milestones

1. Build and verify all three provider integrations against real API accounts.
2. Add model selection and provider-specific model discovery.
3. Add a confirmation screen and a typed action-execution interface.
4. Implement scoped Android actions through AccessibilityService and Root adapters.
5. Add post-action verification, cancellation, timeout, and recovery.
6. Add task history and privacy controls.

This is an active development build. The bounded live task loop is an early automation engine, not unrestricted control of every Android app. Generated native projects, full multi-file scaffolding, pixel-based vision, build/test execution on-device, diff-based editing, and automatic recovery remain future milestones.
