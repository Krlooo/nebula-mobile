# Design review

## Purpose

Move one file from a debrid account to 1fichier through the phone, and let the user decide what it may cost
before any download link is created.

## Theses

**Visual.** A calm decision sheet. Warm light and deep dark grounds, one accent, a heavy title, ruled rows of
label and value, tabular figures. The one recognisable element is the route, source to 1fichier.
No artwork, gradient, elevation or dynamic colour.

**Interaction.** At most one filled action, at the bottom, within thumb reach. Costly and destructive second
actions are text buttons. Only progress moves. Nothing loops and there are no screen transitions.

## Decisions

| Decision | Reason |
| --- | --- |
| On a network that can cost money, the filled action is "Esperar a la Wi-Fi" | The easy tap must not spend money |
| Consent is a separate text button, for that start only | It cannot be given by habit |
| That button states the amount | With large text the cost notice can be off screen while the button is not |
| Listing on a metered network waits for its own tap, under a filled "Elegir Wi-Fi" | A list costs data too, and that tap must not allow a transfer |
| "Deteniendo" replaces the state and the buttons once a stop is recorded | A DNS lookup can delay the end by seconds |
| Numbers are formatted in Spanish whatever the phone language | All copy is Spanish |
| Sizes are decimal MB and GB; the rate limit and its choices are MiB/s everywhere | Providers count sizes in decimal units; the rate policy is defined in MiB/s |
| "No está en 1fichier" asks for confirmation; "send again" is never the filled action of an uncertain job | A second upload may duplicate the file and spends the traffic again |
| "Detener" pauses, "Cancelar envío" drops; only cancel asks, and only while sending | They are different outcomes |
| Download and upload are two bars, each from real bytes | Both directions are billed |
| Disabled live transfers are explained where the action would be | A greyed button gives no reason |
| 1fichier is connected from the source screen, as the destination | Without its key nothing can be sent |
| The top bar scrolls with the content; a rule shows when more content is below the actions | Room for large text |
| From 840 dp, list and task sit side by side; other screens are a centred column | Both panes already existed |
| Progress uses Material's progress spec, without bounce | The motion scheme of the installed Material 3 version is not public |

## Usability heuristics

The [ten heuristics of Nielsen Norman Group](https://www.nngroup.com/articles/ten-usability-heuristics/).

| Heuristic | What the screens do | Open problem |
| --- | --- | --- |
| Visibility of system status | The task title states the real state; bytes and bars for both directions; test banner on every screen | No speed or time left |
| Match with the real world | Spanish words and number formats; no codes | "MiB/s" for the rate limit, while sizes are in MB |
| User control and freedom | Back everywhere, stop and cancel, consent only per start | A stopped transfer cannot resume from where it was |
| Consistency and standards | Same place for actions, same rows, Material controls | "Volver a los archivos" and the back arrow do the same |
| Error prevention | One job per review, confirmations for irreversible choices, unknown or too large sizes cannot be sent | A file that changes at the source is only found when the transfer starts |
| Recognition rather than recall | File, route, size and network are shown where the decision is made | The list does not show which files were already sent |
| Flexibility and efficiency | Queue, search in a folder, rate limit, background switch | No multiple selection; search does not look into subfolders |
| Aesthetic and minimalist design | No decoration or statistics | The review is longer than one small screen |
| Recognise, diagnose and recover from errors | Every reason says what happened and what to do | Provider errors are one general message |
| Help and documentation | Short text next to the control it explains | No help screen |

Also open: with 200 % font on a 360x640 window, the cost notice is below the first screenful while both
buttons are visible. The button states that it uses data and how much.
A receipt check on a metered network is one tap on "Comprobar recibo", with a line beside it that says it uses data.

## References

Used for the choices above. No sample code or artwork was copied.

- Layout: <https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-and-nav-patterns>
- Accessibility: <https://developer.android.com/guide/topics/ui/accessibility/apps>
- Edge to edge: <https://developer.android.com/develop/ui/compose/system/insets>
- Foreground services: <https://developer.android.com/develop/background-work/services/fgs>
- [Jetcaster](https://github.com/android/compose-samples/tree/main/Jetcaster) for hierarchy and
  [Jetsnack](https://github.com/android/compose-samples/tree/main/Jetsnack) for a reachable action

## Contrast

WCAG 2 ratios, computed by `UiRulesTest`. Text needs 4.5, bars and control outlines need 3.

| Pair | Light | Dark |
| --- | --- | --- |
| Text on ground | 15.90 | 17.45 |
| Secondary text on ground | 6.11 | 9.35 |
| Action text on ground | 7.80 | 13.17 |
| Label on filled button | 8.13 | 11.57 |
| Cost notice | 9.44 | 10.52 |
| Failure title on ground | 7.26 | 8.96 |
| Test banner | 15.90 | 17.45 |
| Progress on track | 5.75 | 7.88 |
| Switch and field outline | 6.11 | 9.35 |

## What was checked, and how

- Robolectric tests through the activity in test mode: source to receipt, double tap, metered network,
  missing receipt, activity recreation, and a typed key that is absent from saved state.
- Direct tests of the review with live transfers disabled, low battery, unknown size, too large and roaming,
  of the resume button on a metered network, of the stopping state, and of a text for every reason.
- Images drawn by `ScreensTest` into `app/build/outputs/screens` and looked at: 412x915 light and dark,
  360x640 with 200 % font, and 1280x800. They use generated data.

## Not checked

- The automated checks do not cover a physical device or emulator, and no device results are recorded here.
  That includes fonts, insets, the keyboard and predictive back.
- No TalkBack or Switch Access run. Focus order and announcements are untested.
- "Remove animations" relies on the Compose default and was not tried.
- No tablet, foldable or window resize verification beyond one drawn image.
- The notification permission dialog and the settings screens it links to were not exercised.
- No usability test with people.
