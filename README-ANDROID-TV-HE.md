# Chosen Player — The Coronation (Android TV & Android)

אפליקציית **Kotlin + Jetpack Compose for TV + Media3 ExoPlayer** ייעודית ל-Android TV (סטרימרים וטלוויזיות חכמות עם שלט) ולמכשירי Android.

## יכולות עיקריות
- **ממשק TV מותאם לשלט (D-Pad):** כרטיסים עם מסגרת זהב זוהרת בפוקוס, תפריט ניווט צידי נקי (ללא Export M3U), זאפינג בין ערוצים עם חיצי למעלה/למטה ודילוג 15 שניות בימינה/שמאלה.
- **תמיכה רב-פרוטוקולית:** Xtream Codes, Stalker / MAG250 (כולל זיהוי אוטומטי של נתיב פורטל) ורשימות M3U.
- **חיפוש ערוצים גלובלי ב-Live TV:** חיפוש מיידי בכל הקטגוריות של השרת המחובר.
- **לוח שידורים (EPG) ולוח שידורי ספורט (Live Sports):** מנוע XMLTV חסכוני בזיכרון עם `epg-sources.json` מובנה.
- **ארכיון Catchup:** צפייה בתוכניות עבר (בשרתי Xtream תומכים).
- **VOD וסדרות + IMDb + תרגומים:** פוסטרים, תקצירים ודירוגי IMDb ללא מפתח API, וחיפוש תרגומים מובנה מ-Wizdom ו-OpenSubtitles עם תיקון קידוד עברית (Windows-1255 → UTF-8).
- **אבטחה ופרטיות:** הצפנת MAC וסיסמאות מקומית באמצעות Android Keystore (AES-256-GCM).
- **עדכון APK מתוך האפליקציה:** בדיקה והורדה ישירה של גרסאות עתידיות מ-GitHub Releases.

## איך לבנות קובץ APK אוטומטית בחינם ב-GitHub (בלי Android Studio)
1. צור מאגר חדש ב-GitHub (למשל `chosen-player-android`).
2. העלה אליו את כל הקבצים והתיקיות שבתוך `ChosenPlayerAndroid` (כולל תיקיית `.github/workflows/build-android-apk.yml`).
3. היכנס ללשונית **Actions** במאגר — ה-Workflow בשם `Build Chosen Player Android TV APK` ירוץ אוטומטית (כ-4–5 דקות).
4. בסיום הריצה, גלול מטה ל-**Artifacts** והורד את `ChosenPlayer-AndroidTV-v1.0.apk`.
