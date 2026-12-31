# ULTRON for Android

A small Android app that watches ServiceDesk Plus Cloud (portal `itdesk`) and speaks ticket alerts, even with the screen off.

- New tickets in IT Helpdesk Hardware Team, IT Helpdesk Applications Team and IT Network (said first)
- "You have one new ticket" when a ticket is assigned to you
- "Ticket … has been taken by …" when someone picks a ticket from the unassigned queue
- SLA warnings 2 hours and 30 minutes before the due time (On Hold skipped)
- A phone notification for each alert; tap it to open the ticket in ServiceDesk Plus
- Checks every 60 seconds from 8 AM to 6 PM India time, then goes quiet; starts itself at 8 AM
- Male voice: English (British) or Telugu
- Wishes you each morning: good morning, festivals and holidays (New Year, Sankranti, Republic Day, Independence Day, Christmas…), Monday and Friday lines, and a 6 PM goodbye

It only **reads** tickets (scope `SDPOnDemand.requests.READ`). The Zoho keys stay in the app's private storage on the phone.

## Build

Every push to `main` builds the APK on GitHub Actions and publishes it under **Releases** as `ULTRON.apk`. Easiest from a phone: open https://github.com/prabhakaradmin52-sys/ultron-android-/releases/latest and tap **ULTRON.apk**.

## Connect to ServiceDesk Plus (once)

1. Open https://api-console.zoho.com and sign in with your work account.
2. **Add Client → Self Client → Create.** Copy the **Client ID** and **Client Secret**.
3. On the **Generate Code** tab, enter the scope `SDPOnDemand.requests.READ`, pick 10 minutes, any description, and press **Create**. Copy the code.
4. In the ULTRON app, paste the three values and tap **Connect** within those 10 minutes.

## Phone settings

- Allow notifications when asked.
- Tap **Allow running with screen off** (battery optimisation off for ULTRON).
- Some phones (Xiaomi, Oppo, Vivo, Samsung) have extra "auto-start" or "sleeping apps" lists; allow ULTRON there too.
- Closing the app (back button or swiping it away) does not stop ULTRON; a watchdog alarm restarts him if the phone ends him. Only the **Stop** button (or Force stop in Settings) stops him.
