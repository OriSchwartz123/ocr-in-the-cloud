# Glossary

Maps each Hebrew term used in the design discussions to the single English term used in this repository's documents. Use only the English terms listed here.

## Components and roles

- אפליקציה מקומית → local application
- לקוח → client (one running local application)
- מנהל → manager
- עובד → worker
- רכיב → component
- סקריפט ניקוי → cleanup script
- רכיב "דוור" → "postman" component
- מודול משותף → shared module

## Work units and data

- העבודה → the assignment
- עבודה עמ׳ N → assignment p. N
- ה־Readme → the Learner Lab Readme
- משימה → task (one client's input file and its processing)
- תמונה → image
- קישור → link (the image URL as it appears in the input file)
- קובץ קלט → input file
- שורה / מספר שורה → line / line number
- טקסט שחולץ → extracted text
- קובץ סיכום → summary file
- מזהה משימה → task ID
- מזהה לקוח → client ID
- מזהה → ID

## Messages

- הודעה → message
- גוף ההודעה → message body
- סוג ההודעה → message type
- משימה חדשה → new task (message)
- משימת תמונה → image task (message)
- תוצאת OCR → OCR result (message)
- סיום / הודעת סיום → done / done message
- terminate → `terminate` (message); kept in English
- תשובה → response
- תוצאה → result
- תוצאת שגיאה → error result
- מאפייני הודעה → message attributes
- מפריד → delimiter
- ניתוב → routing

## Queues (SQS)

- תור → queue
- תור כניסה → input queue
- תור כניסה משותף → shared input queue
- תור עובדים → worker queue
- תור תוצאות → results queue
- תור תשובות → response queue
- תור בקרה → control queue
- תור הודעות מתות → dead-letter queue
- תור יתום → orphaned queue
- קבצים יתומים → orphaned files
- מרוץ → race
- כתובת (של תור) → queue URL
- כתובת החזרה → return queue URL
- למשוך / משיכה → receive
- מונה משיכות / ספירת משיכות → receive count
- בלתי נראית → invisible
- להאריך / הארכה → extend / extension
- הודעות שממתינות → waiting messages
- הודעות בעיבוד / הודעות בטיפול → in-flight messages
- מסירה at-least-once → at-least-once delivery
- צרכן → consumer
- לשחרר (הודעה) → release (a message)
- נמסרת (הודעה) → delivered (message)
- קבוצת הודעות → message group
- תור רגיל → standard queue

## Instances and lifecycle (EC2)

- מופע → instance
- יצירה (של מופע) → creating (an instance)
- להפעיל / הפעלה (של מופע) → launch
- לפתוח (עובד) → launch (a worker)
- עלייה / עולה → startup / starts up
- לסיים / סיום (של מופע) → terminate / termination
- לעצור / עצירה (של מופע) → stop
- מופעלים מחדש → restarted
- זמן ההפעלה (של מופע) → launch time
- זמן השליחה (של הודעה) → send time
- השעון של AWS → the AWS clock
- סגירה / נסגר / לסגור (של מנהל או עובד) → shutdown / shuts down / shut down
- בעלייה (סטטוס בתג) → starting
- בסגירה (סטטוס בתג) → shutting-down
- לסגירה (סימון בתג) → marked for shutdown
- כיבוי מבפנים → shutdown from inside (instance-initiated shutdown)
- כיבוי מערכת → system-wide shutdown
- קריסה / קרס → crash / crashed
- מת → dead
- תקוע → stuck
- תג / לתייג → tag
- מפתח (של תג) → tag key
- מה מפעיל (כיבוי) → trigger
- נוהל → procedure
- אשראי מעבד → CPU credits
- מצב האשראי → credit mode
- מצב רגיל → standard mode
- ברירת המחדל של t3 (שימוש לא מוגבל) → unlimited mode
- בסיס (ביצועי המעבד) → baseline
- פעיל (סטטוס) → active
- דופק → heartbeat
- חותמת דופק → heartbeat timestamp
- חיות → liveness
- החמצה → miss
- תהליכון → thread
- תמונת מכונה → machine image (AMI)
- סוג מופע → instance type
- אזור → region
- ליבות וירטואליות → vCPUs
- זוג מפתחות → key pair
- פרופיל מופע → instance profile
- תפקיד → role
- סשן → session
- תקציב → budget
- נתוני ההוצאה → spending data
- טיימר → timer
- מושבת / השבתה → deactivated / deactivation

## Capacity and scaling

- תקרה → cap
- תקרה כוללת (של מופעים) → global instance cap
- תקרת עובדים למנהל → per-manager worker cap
- מקום (בתקרה) / מקומות פנויים → slot / free slots
- מקום (אצל מנהל) → free capacity
- קיבולת → capacity
- מנהל זמין → available manager
- מלא → full
- יעד → target
- עומס → load
- הגדלה / הקטנה → scale up / scale down
- היסטרזיס → hysteresis
- מרווח → margin
- סף → threshold
- בדיקה תקופתית → periodic check
- רשת ביטחון → safety net
- הגבלת קצב → rate limit
- סקיילבילי / סקיילביליות → scalable / scalability

## Storage (S3)

- דלי → bucket
- תיקייה → folder
- קידומת → prefix
- סיומת ייחודית → unique suffix
- מיקום ב־S3 → S3 location
- בריחה (של טקסט ב־HTML) → escaping

## Errors and failures

- חריגה → exception
- שגיאה → error
- שגיאת זיכרון → out-of-memory error
- תיאור השגיאה → error description
- שגיאה קבועה → permanent error
- שגיאה זמנית → transient error
- שגיאה סופית → final error result
- כשל → failure
- נקודת כשל יחידה → single point of failure
- ניסיון חוזר → retry
- שחזור → recovery
- מחזור חיים → lifecycle
- ניפוי שגיאות → debugging

## Project and deployment

- ג׳אר → JAR
- תלות / תלויות → dependency / dependencies
- תלויות נייטיביות → native dependencies
- פריסה → deployment
- אישורים → credentials
- הרשאות → permissions
- גיבוב → hash

## Document structure

- החלטה → Decision
- הקשר → Context
- למה → Why
- אפשרויות שנשקלו ונדחו → Options considered and rejected
- השלכות → Consequences
- לשאול בכיתה → ask in class
- לוודא / לבדוק → verify
- בחינה → exam
