# ScatterLog

See where your time scatters. ScatterLog keeps a permanent history of your Android app usage, grouped into categories you make yourself. The app has no internet permission, so everything stays on your phone.

ScatterLog is a modified version of [UsageDirectPlus](https://github.com/aahmozart/UsageDirectPlus) by aahmozart, which is based on [usageDirect](https://codeberg.org/fynngodau/usageDirect) by Fynn Godau. Most of the app is their work.

**Status:** early test version.

## Features

Added in ScatterLog (since December 2026):

- Your own app categories, with today's split and their history by day, week or month as percentages, lines or bars
- Usage by category with the apps in it, and by time of day with a heatmap of the week
- Choose which categories a chart shows, and compare one with its daily limit
- Daily limits per category, with a popup over the app you are using once you reach one
- Optional bedtime reminder on the evenings you choose, shown while you are using the phone
- Optional notification with today's usage and how often you checked the device
- Import of exported databases, including those made by UsageDirectPlus
- Import of the ZIP file exported by "App Usage - Manage/Track Usage" (not affiliated with that app)
- Exports always include the most recent data

From UsageDirectPlus and usageDirect:

- Every app session with its start and end time, plus screen and unlock events
- Timelines, clock pie charts, weekday averages and a widget
- Export to a folder of your choice, on demand or on a schedule

## Permissions

| Permission | Used for |
|---|---|
| Usage access | Reading which apps were used, and when |
| List of installed apps | App names and icons |
| Display over other apps | Limit and bedtime popups. Optional: without it you get a notification |
| Notifications, foreground service | Limits, bedtime and today's usage |
| Run at startup | Keeping limits active after a restart |

## Building

Needs JDK 17 and the Android SDK (API 34).

```bash
git clone https://github.com/intelati26/scatterlog.git
cd scatterlog
./gradlew :Application:assembleDatabaseDebug
```

The APK is written to `Application/build/outputs/apk/database/debug/`. The `database` flavor is ScatterLog itself; the `system` flavor is the original's smaller variant without its own history.

Run the tests with `./gradlew :Application:testDatabaseDebugUnitTest :Application:testSystemDebugUnitTest`.

## Database schema (v11)

### Tables from usageDirect
- **usageStats** — daily aggregate usage per app (day, timeUsed, applicationId, hidden)
- **lastUsed** — last-used timestamp per app
- **colors** — user-assigned app colors

### Tables added by UsageDirectPlus

#### usageIntervals
| Column | Type | Notes |
|---|---|---|
| beginTime | INTEGER NOT NULL | Epoch ms, composite PK |
| endTime | INTEGER NOT NULL | Epoch ms |
| applicationId | TEXT NOT NULL | Package name, composite PK |

Indices: `applicationId`, `beginTime`

#### screenEvents
| Column | Type | Notes |
|---|---|---|
| timestamp | INTEGER NOT NULL | Epoch ms, PK |
| eventType | INTEGER NOT NULL | 15=SCREEN_ON, 16=SCREEN_OFF, 17=KEYGUARD_SHOWN, 18=KEYGUARD_HIDDEN |

Index: `timestamp`

### Tables added by ScatterLog
- **categories**: name, color and position of each category
- **appCategories**: which category an app belongs to
- **categoryLimits**: minutes per day, and minutes until the next reminder

## Verification queries

After the first sync cycle, you can inspect the exported database:

```sql
-- Recent app usage intervals
SELECT * FROM usageIntervals ORDER BY beginTime DESC LIMIT 20;

-- Unlock count today (API 28+ devices)
SELECT COUNT(*) FROM screenEvents
WHERE eventType = 18
  AND timestamp >= strftime('%s','now','start of day') * 1000;

-- Daily screen-on time from intervals
SELECT date(beginTime/1000, 'unixepoch', 'localtime') AS day,
       SUM(endTime - beginTime) / 1000.0 / 60 AS minutes
FROM usageIntervals
GROUP BY day
ORDER BY day DESC;
```

## Dependencies

All libraries in the app have licenses compatible with GPL-3.0:

| Library | License |
|---|---|
| AndroidX, Material Components, Kotlin, kotlinx.coroutines, Guava ListenableFuture, Error Prone annotations | Apache-2.0 |
| [PrettyTime](https://github.com/ocpsoft/prettytime), [SmartTabLayout](https://github.com/ogaclejapan/SmartTabLayout), [Pikolo](https://github.com/Madrapps/Pikolo) | Apache-2.0 |
| [chartDirect](https://codeberg.org/fynngodau/chartDirect) | MIT |
| [TypedRecyclerView](https://codeberg.org/fynngodau/TypedRecyclerView), [librariesDirect](https://codeberg.org/fynngodau/librariesDirect) | CC0-1.0 |

## License

GNU General Public License, version 3 or later. See [LICENSE](LICENSE).

ScatterLog is not maintained or endorsed by the authors of the projects it is based on. Please report problems [here](https://github.com/intelati26/scatterlog/issues), not to them.

usageDirect was itself forked from the Android sample [AppUsageStatistics](https://github.com/googlesamples/android-AppUsageStatistics) (Copyright 2017 The Android Open Source Project, Inc., Apache-2.0).
