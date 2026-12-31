# Network and power

## Networks

| Network | Behaviour |
| --- | --- |
| Unmetered Wi-Fi | Runs |
| Metered Wi-Fi, mobile data, roaming | Runs only with your consent |
| Unknown (no validated network, captive portal, Ethernet, VPN that hides the transport) | Never runs |
| None | Never runs |

Consent covers one job, on one network, of one kind, for one start. It is not saved.

A transfer is bound to the network where it started. If that network is lost or changes kind,
both connections close at once. The app does not move to another network.

## Traffic

The file is downloaded and uploaded, so the estimate is twice its size.
It does not include retries or protocol overhead.
A file of unknown size, or above 300 GB, cannot be confirmed.

## Battery and heat

| Condition | Effect |
| --- | --- |
| Battery below 15 % and not charging | Stops |
| Thermal status severe or worse | Stops |
| Thermal status moderate | At most 1 MiB/s |
| Battery saver on | At most 1 MiB/s |

You can set 1, 2, 5 (default) or 10 MiB/s, or no limit. The lowest limit applies.

## Leaving the app

Background transfers are off by default. Then, leaving the app pauses the transfer.
Screen rotation does not, and a system screen that the app opens has up to 120 seconds.
The screen stays on while a transfer runs in the foreground.

With background transfers on, a notification with a stop action shows while the session runs.
It covers transfers that you start. Nothing restarts on its own after you stop.

## Waiting jobs

A waiting job starts on its own when unmetered Wi-Fi arrives or another transfer succeeds, while the app
is open or a background session runs. A job that starts when Wi-Fi arrives gets no background session,
so it pauses if you leave the app.

A paused or failed job starts again from byte 0, only when you ask, and uses the traffic again.

## No polling

Network, battery, power saver and thermal changes come from system callbacks.
