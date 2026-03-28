# Network Egress Policy — Cough Counter

**Version:** 0.1.0  
**Status:** Approved for code-review enforcement  
**PRD Reference:** AC5 — All recorded data remains local to device with no outbound network sync  
**Related:** `docs/security/privacy-threat-model.md`

---

## 1. Policy Statement

> **This application operates with a zero-outbound-network policy.**  
> No user data, audio data, health event data, device identifiers, or diagnostic data may leave the device through any network path — encrypted or unencrypted, first-party or third-party.

This policy is **absolute for MVP** and applies to all app modules, all Gradle dependencies, and all future contributions. Any exemption requires explicit written approval in this document and a corresponding architecture decision record.

---

## 2. Android Manifest Enforcement

### 2.1 Forbidden Permissions

The following permissions **must not appear** in `AndroidManifest.xml` under any circumstances:

```xml
<!-- ALL OF THESE ARE BANNED -->
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
<uses-permission android:name="android.permission.CHANGE_NETWORK_STATE" />
<uses-permission android:name="android.permission.CHANGE_WIFI_STATE" />
```

### 2.2 Required Network Security Configuration

`res/xml/network_security_config.xml` must be present and reference the manifest:

```xml
<!-- AndroidManifest.xml <application> tag -->
android:networkSecurityConfig="@xml/network_security_config"
```

```xml
<!-- res/xml/network_security_config.xml -->
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <!-- Block all cleartext traffic -->
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors>
            <!-- No trust anchors — no TLS connections should be made at all -->
        </trust-anchors>
    </base-config>
    <!-- No domain-config entries — zero permitted endpoints -->
</network-security-config>
```

> **Rationale:** Even though `INTERNET` permission is absent, the Network Security Config provides defence-in-depth: if a transitive dependency attempts a socket connection, Android will block it at the OS level and log a security exception.

---

## 3. Banned SDK Categories

The following SDK categories are **permanently banned** from the dependency graph unless an explicit exemption is approved:

### 3.1 Analytics and Event Tracking

| SDK | Gradle Artifact | Reason |
|---|---|---|
| Firebase Analytics | `com.google.firebase:firebase-analytics` | Uploads usage events and device identifiers |
| Mixpanel | `com.mixpanel.android:mixpanel-android` | Uploads user interaction events |
| Amplitude | `com.amplitude:android-sdk` | Uploads behavioral telemetry |
| Segment | `com.segment.analytics.android:analytics` | Forwards events to cloud destinations |
| Heap Analytics | `io.heap.android:heap-android-client` | Auto-captures interactions with cloud egress |

### 3.2 Crash Reporters with Cloud Egress

| SDK | Gradle Artifact | Reason |
|---|---|---|
| Firebase Crashlytics | `com.google.firebase:firebase-crashlytics` | Uploads stack traces with potential health context |
| Sentry | `io.sentry:sentry-android` | Uploads crash reports and breadcrumbs to Sentry cloud |
| Bugsnag | `com.bugsnag.android:bugsnag-android` | Uploads diagnostic data to Bugsnag cloud |
| Datadog | `com.datadoghq:dd-sdk-android` | Uploads traces, logs, and RUM data |
| Rollbar | `com.rollbar:rollbar-android` | Uploads exception data |
| Instabug | `com.instabug.library:instabug` | Uploads bug reports and screen recordings |

### 3.3 Remote Configuration and Feature Flags

| SDK | Gradle Artifact | Reason |
|---|---|---|
| Firebase Remote Config | `com.google.firebase:firebase-config` | Makes outbound requests to Firebase |
| LaunchDarkly | `com.launchdarkly:launchdarkly-android-client-sdk` | Streams from LaunchDarkly servers |
| Optimizely | `com.optimizely.ab:android-sdk` | Fetches experiments from remote endpoints |

### 3.4 Advertising and Tracking

| SDK | Gradle Artifact | Reason |
|---|---|---|
| Google Ads / AdMob | `com.google.android.gms:play-services-ads` | Device ID and ad telemetry upload |
| Facebook Audience Network | `com.facebook.android:audience-network-sdk` | Third-party tracking |
| Any Ad Network SDK | (any) | Categorically banned — health app context |

### 3.5 Cloud Sync / Storage Clients

| SDK | Gradle Artifact | Reason |
|---|---|---|
| Firebase Firestore | `com.google.firebase:firebase-firestore` | Syncs data to cloud |
| Firebase Realtime DB | `com.google.firebase:firebase-database` | Syncs data to cloud |
| AWS Amplify | `com.amplifyframework:*` | Cloud data sync |
| Azure Mobile Apps | `com.microsoft.windowsazure.mobileservices:*` | Cloud data sync |

### 3.6 HTTP Clients (Requires Justification)

| SDK | Status | Condition for Allowed Use |
|---|---|---|
| OkHttp | **Banned** (no exemptions for MVP) | — |
| Retrofit | **Banned** (no exemptions for MVP) | — |
| Ktor Client | **Banned** (no exemptions for MVP) | — |
| `java.net.HttpURLConnection` | **Banned** (no exemptions for MVP) | — |
| `java.net.Socket` | **Banned** (no exemptions for MVP) | — |

> If a dependency requires an HTTP client for non-network purposes (e.g., local IPC or testing), this must be reviewed case-by-case and documented as an explicit exemption.

---

## 4. Permitted Network-Adjacent Libraries

| Library | Gradle Artifact | Why Permitted |
|---|---|---|
| Room (SQLite) | `androidx.room:room-*` | Local-only database — no network component |
| WorkManager | `androidx.work:work-runtime-*` | Local task scheduling — no network requirement; `setRequiresNetwork(false)` must be set on any work request |
| DataStore | `androidx.datastore:datastore-*` | Local preferences — no network component |
| TFLite (future) | `org.tensorflow:tensorflow-lite` | On-device inference only; **no** `tensorflow-lite-support-metadata-extract` or model download variant |

---

## 5. Gradle Dependency Enforcement

### 5.1 Manual Audit Checklist (Per PR)

Run and review the following before merging any PR that adds or updates dependencies:

```bash
./gradlew dependencies --configuration releaseRuntimeClasspath | grep -E \
  "firebase|crashlytics|sentry|bugsnag|mixpanel|amplitude|segment|analytics|okhttp|retrofit|ktor|launchdarkly|optimizely|admob|ads|datadog"
```

Expected result: **zero matches**.

### 5.2 Transitive Dependency Exclusion

If a permitted library introduces a banned transitive dependency, exclude it explicitly:

```kotlin
// build.gradle.kts example
implementation("some.library:artifact:1.0.0") {
    exclude(group = "com.google.firebase", module = "firebase-analytics")
    exclude(group = "io.sentry", module = "sentry-android-core")
}
```

Document the exclusion with a comment explaining why the transitive dep was present and that it is intentionally excluded for privacy reasons.

### 5.3 Automated Check (Recommended)

Add a Gradle task or CI check that fails the build if banned artifacts appear in the dependency tree:

```kotlin
// build.gradle.kts — add to root project
tasks.register("auditNetworkDeps") {
    doLast {
        val banned = listOf(
            "firebase-analytics", "firebase-crashlytics", "firebase-database", "firebase-firestore",
            "sentry-android", "bugsnag-android", "mixpanel-android", "amplitude",
            "okhttp", "retrofit", "ktor-client", "launchdarkly", "play-services-ads"
        )
        val deps = configurations["releaseRuntimeClasspath"].resolvedConfiguration
            .resolvedArtifacts.map { it.moduleVersion.id.toString() }
        val violations = deps.filter { dep -> banned.any { ban -> dep.contains(ban) } }
        if (violations.isNotEmpty()) {
            error("BANNED network/analytics dependencies detected:\n${violations.joinToString("\n")}")
        }
    }
}
tasks.named("assembleRelease") { dependsOn("auditNetworkDeps") }
```

---

## 6. Runtime Verification Protocol

### 6.1 Network Inspection Test (Required Before Each Release)

1. Install release build on test device
2. Start mitmproxy or Charles Proxy on dev machine; configure device to route through proxy
3. Start cough monitoring, run for 5 minutes, trigger 10+ synthetic cough events
4. Navigate all app screens (history, correction, settings if any)
5. Stop monitoring
6. **Expected result:** Zero HTTP/HTTPS requests in proxy log  
   **Pass criteria:** Connection log is empty for app process (`<package_name>`)

### 6.2 ADB Network Stats Check

```bash
# Get UID for the app
adb shell dumpsys package <package_name> | grep userId

# Reset network stats
adb shell cmd netstats reset

# Run app under test for 5 minutes

# Check network usage for app UID
adb shell dumpsys netstats | grep -A 5 "uid=<APP_UID>"
```

**Expected result:** `rxBytes=0` and `txBytes=0` (or negligible OS-level ephemeral DNS, not app-initiated).

---

## 7. Code Review Checklist (Enforceable)

Reviewers **must** verify the following on every PR touching any source file or `build.gradle`:

- [ ] **No INTERNET permission:** `grep -r "INTERNET" app/src/main/AndroidManifest.xml` returns zero results
- [ ] **No ACCESS_NETWORK_STATE:** `grep -r "ACCESS_NETWORK_STATE" app/src/main/AndroidManifest.xml` returns zero results
- [ ] **No HTTP client imports:** Zero occurrences of `okhttp3`, `retrofit2`, `io.ktor.client`, `HttpURLConnection`, `java.net.URL`, `java.net.Socket` in `app/src/main/`
- [ ] **No banned SDK in build.gradle:** Dependency audit command (§5.1) returns zero matches
- [ ] **Network Security Config present:** `res/xml/network_security_config.xml` exists with `cleartextTrafficPermitted="false"` and zero `domain-config` entries
- [ ] **No WorkManager requests with network requirement:** Any `WorkRequest` built in production code must include `.setRequiresNetwork(false)` or equivalent constraint omission
- [ ] **No transitive banned deps introduced:** New dependencies verified with `./gradlew dependencies` output
- [ ] **Runtime test passed:** For releases, mitmproxy/Charles inspection result documented in PR description

---

## 8. Exemption Process

Any future requirement to add network capability (e.g., optional cloud backup, user-initiated export) must:

1. Create an Architecture Decision Record (ADR) in `docs/architecture/adr/`
2. Document: the use case, data types transmitted, user consent mechanism, encryption in transit, and deletion rights
3. Obtain sign-off from at least one security reviewer
4. Update this policy with the specific exemption, scope, and conditions
5. Add E2E tests that verify data transmitted matches exactly the consented scope

**No exemptions are active for version 0.1.0.**

---

## 9. Policy Violations

Any code merged to `main` that violates this policy must be:

1. **Identified and flagged** in a GitHub Issue tagged `security` and `policy-violation` within 24 hours of discovery
2. **Reverted or patched** in the same sprint/cycle
3. **Post-mortemed** if user data may have been exposed

The on-device-only guarantee (AC5) is a core product commitment and a violation is treated as a **Critical** security incident.
