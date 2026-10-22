# AviumSmartSidebar

System side panel + mini window entry point for the AviumUI smart multi-window feature.

## What it is

A `system_ext` privileged, platform signed application that SystemUI binds to. It draws the
narrow side panel (`TYPE_APPLICATION_OVERLAY`) that appears when the user long-swipes from a
screen edge, and launches applications as mini windows
(`WINDOWING_MODE_MINI_WINDOW_EXT`).

It is **not** a launcher and **not** a general purpose floating window app: the floating window
itself is implemented by the window manager (`PopUpWindowController`), this app only decides what
to launch and when.

## Layout

```
aidl/       shared AIDL + constants/config helper (module smart-sidebar-api)
src/        the application
res/        strings (en, zh, zh-Hant)
```

## Build

```
m AviumSmartSidebar
```

## Debug

```
adb shell dumpsys activity service org.avium.smartsidebar/.SidebarService
adb shell settings list system | grep smart_sidebar
adb shell settings put system smart_sidebar_side 2
adb logcat -s SmartSidebar
```
