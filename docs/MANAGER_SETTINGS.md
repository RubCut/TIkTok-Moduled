# Manager settings

The native Compose settings screen is an index of six destinations: appearance
and language, startup and behavior, updates, notifications, logs and diagnostics,
and access and permissions. Every index row explains what is inside. Non-obvious
options have descriptions in English, Russian and Ukrainian.

`SettingsSection` defines the index and app-bar titles. `SettingsNavigation`
defines depth and parent destinations. Diagnostics opened from the logs section
returns to that section; the existing modules shortcut returns to the settings
index. Tab navigation, saved scroll state and system Back use the existing host.
Screen titles retain the Google Sans / Google Sans Flex script selection.
The compact app bar stays pinned inside settings sections so the title and Back
button remain available while reading longer descriptions.

Settings retain their existing keys, defaults and on-disk format. A change only
updates the visible selection after saving succeeds; a failed write shows the
existing error message. Only the manager and module background-check switches
reschedule update jobs, and their checks remain independent. Original TikTok
checks and their notification switch were removed with the APKMirror integration;
legacy stored values are retained but do not schedule jobs or network requests.
Descriptions distinguish catalog refresh from installation and explain Android
notification permission and individual channels. Choosing language opens the
existing Android app-language settings on Android 13 and later.

The saved log-detail and automatic crash-copy settings have no recording/copying
consumer in the manager. Their controls are disabled and explicitly described as
unavailable; stored values are preserved without suggesting privacy guarantees.
The existing manual diagnostics copy and export actions remain accessible.

The redesign does not modify runtime, patching, module configuration, repositories,
signing keys, manager version or installation/export behavior.
