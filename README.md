# ANON SKY Mobile

**ANON SKY — ORBIT CORE** is a native Android AI-control project targeting a user-authorized, task-oriented assistant.

## Current milestone: Voice Agent Foundation v0.3.0

- Native Kotlin + Jetpack Compose application shell.
- Obsidian Blue control-center UI.
- On-demand root capability probe (`su -c id` only).
- User-enabled AccessibilityService foundation.\n- Turkish speech-to-text capture through Android SpeechRecognizer (runtime microphone permission).\n- Voice-first control panel that displays recognized speech and clearly indicates that AI task execution is not yet connected.
- GitHub Actions debug APK build.

## Security model

- Root checks run only after the user taps the diagnostic action.
- The root probe performs an identity check only; it does not run arbitrary shell commands.
- Accessibility access must be enabled manually by the device owner in Android Settings.
- The foundation service does not collect screen text or execute gestures.
- Future task execution must use explicit user intent, scoped permissions, action policies, and result verification.
- API secrets must never be embedded in the APK.

## Build

The GitHub Actions workflow builds a debug APK on pushes to `main` and on pull requests.

To build locally with JDK 17 and Gradle 8.13:

```bash
gradle --no-daemon :app:assembleDebug
```

Output:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Planned milestones

1. Foundation and dashboard.
2. Root and non-root control adapters.
3. Screen understanding and OCR.
4. Task planner and guarded action executor.
5. Verification, recovery, and task history.
6. Model routing, conversational reasoning, voice response, and local fallback.
7. Performance, privacy, and release hardening.

This repository is under active development. The current build is a foundation, not a fully autonomous phone controller.
