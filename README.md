# NemoTrans

Google Translate, For Apps. Scope Them Up For Fun !

#### Installation Process (Options)

1. ADB (Android Debug Bridge)
    ```bash
    adb install -r --force-queryable app-debug.apk
    ```
2. PM (Package Manager)
    ```bash
    pm install -r --force-queryable app-debug.apk
    ```

#### View Logs

```bash
adb logcat -s NemoHook NemoTranslator NemoBridge
```
