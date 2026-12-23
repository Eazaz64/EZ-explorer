# EZ Explorer

My own fast file manager for Android. No ads, no account, no internet permission.

## Build the APK with GitHub
1. Make a new repository and upload everything in this folder. Keep the hidden `.github` folder.
2. Open the **Actions** tab. "Build APK" starts by itself.
3. When it's green, open it and download **EZExplorer-apk**. Unzip it and install `EZExplorer.apk`.
4. On first start tap **Give access** and turn on "All files access".

Every build is signed with the same key (`app/ezexplorer.keystore`), so updates install over the old version.
Keep the repository private, because anyone with that key could make an update for this app.

## Where things are (`app/src/main/java/com/eazaz/ezexplorer`)
| File | What it does |
| --- | --- |
| Core.kt | Reading folders, sorting, the "Select by" filter |
| Ops.kt | Copy, move, delete, recycle bin, folder sizes |
| Panes.kt | Folder screen, hold-and-drag selection, swiping windows, home |
| MainActivity.kt | Top and bottom bars, menus, loading box |
| Thumbs.kt | Small pictures for photos, videos and APKs |
| Files.kt | Opening, sharing, the phone's media index |
| Ui.kt | Colours, buttons, pop-ups, job animations |
| JobService.kt | Keeps long jobs running in the background |
