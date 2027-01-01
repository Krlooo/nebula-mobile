# Network and power

## Networks

| Network | Behaviour |
| --- | --- |
| Unmetered Wi-Fi | Runs |
| Metered Wi-Fi, mobile data, roaming | Runs only with your consent |
| Unknown (no validated network, captive portal, Ethernet, VPN that hides the transport) | Never runs |
| None | Never runs |

Consent covers one job, on one network, of one kind, for one start. It is not saved.
The button that gives it states the amount.

The exception is a receipt check. On a metered network the tap on "Comprobar recibo" is the consent: one small
request, on that network only, with no amount. The screen says beside the button that it uses data.

A transfer or a receipt check is bound to the network where it started. If that network is lost or changes kind,
or the app may no longer run, its connections close at once. The app does not move to another network.
Stopping or cancelling also ends a receipt check. A stopped check leaves the job uncertain.

A DNS lookup in progress cannot be interrupted. After a stop, the screen says "Deteniendo" until it returns.

## Browsing

Listing your library uses a little data too. On metered Wi-Fi, mobile data or roaming nothing is requested until
you tap "Usar datos para ver la lista". That consent covers that network, for that visit to the library,
and never a transfer. On an unknown network or none, listing is refused.

A list request in progress is cancelled if the network changes or you leave the app. Nothing reloads on its own.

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

If you block the app's notifications or its channel, background transfers turn off, and a transfer
pauses if the app is not visible. The app checks this when Android reports the change and at each progress update.

## Waiting jobs

A waiting job starts on its own only on unmetered Wi-Fi, with the battery and temperature allowing it,
while the app is open or a background session runs. That happens:

- when you choose "Esperar a la Wi-Fi" or add it to the queue;
- when unmetered Wi-Fi arrives, or you return to the app on it;
- when the battery or temperature recovers;
- after another transfer reaches 1fichier, or fails because of its own file at the source (unsupported, not prepared
  in time or at all, or not the reviewed size).

Any other end of a transfer (a provider or account failure, a missing receipt, a pause, a cancel or a stop) starts
nothing: waiting jobs then need a tap or one of the first three.

After you stop a transfer, waiting jobs stay until you confirm or start one again.
A job that starts on its own after Wi-Fi arrives gets no background session, so it pauses if you leave the app.
If you leave and return while a stopped transfer is still ending, the waiting job does not start on its own.

A paused or failed job starts again from byte 0, only when you ask, and uses the traffic again.

## No polling

Network, battery, power saver, thermal and notification changes come from system callbacks.
