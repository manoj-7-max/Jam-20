# JAM 20 – Eye Break Reminder

JAM 20 is a native Android application for the 20-20-20 eye-rest rule. It uses Kotlin, Jetpack Compose, Room, DataStore, a foreground service, and Android Usage Access. It supports Android 9 and newer (minimum API 28, target API 35).

## Install and set up

1. Open the provided APK on your Android phone. If Android asks, allow the app you used to open the file to install unknown apps. Alternatively, use `adb install -r JAM20.apk` on an authorized device.
2. Open JAM 20 and allow **Notifications** during onboarding. Keep the eye break notification channels enabled for sound, vibration and one-tap access. Device volume, Do Not Disturb and notification channel settings affect alerts.
3. Enable **Usage Access** for JAM 20 in Android settings to see app usage estimates and unlock counts, and to improve recovery after a process interruption.
4. On Android 14 and newer, **Full-screen alerts** opens the system control for full-screen intents. If Android presents a notification, tap **Attend break** to start the countdown. If you tap the alert body, the break screen opens with **Attend Break** and **Skip Break**.
5. Continue to Home and tap **Start tracking**. JAM 20 posts a persistent background tracking notification. If your phone terminates the service due to battery management, review the optional battery settings from JAM 20.
6. Tap **Stop tracking** on Home or switch off **Screen tracking** in Settings to stop reminders and disable boot restoration. **Start after reboot** can be controlled separately.

The foreground service, boot and vibration permissions are declared in the manifest. No Accessibility service, exact alarm, overlay, or wake-lock permission is used. Tracking uses Android's interactive screen state, including an interactive lock screen. The foreground service does not keep the display awake. The visible break activity keeps the display on during the countdown.

## Timing and measurements

- Defaults are 20 active minutes, a warning 1 minute early, and a 20-second break. Tracking pauses on screen-off and continues across apps. An accepted break starts its countdown when the break activity is visible. Closing it early, locking during the countdown, or selecting Skip records a skipped break. An unanswered prompt expires after one minute.
- The next 20-minute cycle starts when the break is resolved. Three attended cycles take 60 active work minutes plus the three breaks. Screen time reports still include any interactive display time during breaks.
- Room saves tracked screen sessions, timeline events, daily usage summaries and break outcomes. Timer checkpoints use monotonic time. Screen sessions are clipped at each device-local day boundary in reports. A break is assigned to its trigger date. Total break time includes time spent in a countdown before skipping. Monthly average divides by calendar days elapsed in the selected month. Attendance percentage uses decided breaks.
- App usage estimates use Android foreground lifecycle and screen/keyguard events. App values can overlap during multi-window use. Historical app estimates depend on the event history Android makes available and observations already cached in Room. Screen time totals are measured separately by JAM 20 while tracking is enabled.
- On an ordinary restart, JAM 20 starts a fresh timer when background startup is enabled. Android force-stop, the system’s active-app Stop control, and manufacturer background policies can interrupt delivery. Reopen JAM 20 and resume tracking if Android does not restore it. Without Usage Access, recovery conservatively resumes from the last recorded checkpoint.

## Build in Android Studio

Open this directory in Android Studio with the Android 35 SDK installed and JDK 17 or newer. Use Gradle sync, then run the `app` configuration on an Android device. From the command line:

```sh
./gradlew assembleDebug testDebugUnitTest
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Keep the same signing key and application ID for in-place updates that retain local data. For distribution, sign release builds with your own maintained release key.

## Device acceptance checks

1. Start tracking, leave the screen on for ten minutes, and turn it off. Wake it after a few minutes and verify that the countdown resumes near 10:00.
2. Leave JAM 20 for another app. Verify a single audible/vibrating warning at 19 accumulated minutes and a break action at 20. Test with full-screen alerts enabled and disabled.
3. Attend a break. Check that the black countdown shows 20 through 1, closes, and records completion. Repeat and skip, then repeat and press Back or lock the display during the countdown. Verify the skipped outcomes.
4. Leave the display on through three cycles and verify three triggers after 60 work minutes plus time spent in the break flows.
5. Reboot with tracking and startup enabled. Unlock and verify a fresh cycle. Stop tracking in JAM 20, reboot again, and verify that no new reminder is posted.
6. Verify Today, app usage, weekly and monthly totals, and a prior date in History. Cross midnight and verify screen minutes are reported on the respective dates.
7. Install an updated build signed with the same key and check that earlier history is still available.

For a quicker device smoke test, set the work interval to 2 minutes, the warning to 1 minute, and the break to 5 seconds. Restore the defaults when finished.

## Download analytics reports

Open **Analytics** and select Today, Last 7 Days, Last 30 Days, or Custom Date Range. Calendar week and month views also support earlier periods. Tap **Download Report** and choose PDF or Excel-compatible CSV.

On Android 10 and newer, the report goes directly to Downloads. On Android 9, choose Downloads in the system file picker and tap **Save**. Use **Share** after saving or **Share last report** in Analytics to send a copy using Android's share sheet.

Reports use the screen sessions, break outcomes, and warning notifications already recorded by JAM 20. Completed and skipped breaks are attributed to their trigger date. Pending breaks are excluded from the completion percentage. The CSV contains summary, daily, warning, and break rows with offset-aware event timestamps. The PDF includes a daily summary, charts, and reminder and break history. Exports stay on the device until you choose to share them.
