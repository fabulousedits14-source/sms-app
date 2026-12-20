# SMS Gateway (Android)

Turns an Android phone into an SMS gateway that uses **its own SIM card**. A laptop (or any device
on the same Wi-Fi / phone hotspot) sends a request to the phone, and the phone sends the SMS.
No accounts, no cloud, no third-party API.

## 1. Get the APK
**Option A - no Android Studio (GitHub):** create a free GitHub repository, upload this whole
folder, open the *Actions* tab -> *Build APK* -> download the `sms-gateway-apk` artifact (app-debug.apk).

**Option B - Android Studio:** *File -> Open* this folder, wait for Gradle sync, then *Build -> Build APK(s)*.

Copy the APK to the phone, open it, allow "install from unknown sources".

## 2. Use it
1. Open **SMS Gateway**, allow the SMS / phone / notification permissions.
2. Tap **Start gateway**. The screen shows an address like `http://192.168.1.50:8080` and an API key.
3. Phone and laptop must be on the same Wi-Fi (or laptop connected to the phone's hotspot).
4. Tap **Keep running in background** and allow it, so Android doesn't kill the app.

## 3. Send from the laptop
```
python tools/send_bulk.py http://192.168.1.50:8080 YOUR_API_KEY customers.txt "Your message here"
```
or with curl:
```
curl -X POST http://192.168.1.50:8080/send -H "Authorization: Bearer KEY" -H "Content-Type: application/json" \
     -d '{"to":"+255712345678","message":"Habari!"}'

curl -X POST http://192.168.1.50:8080/bulk -H "Authorization: Bearer KEY" -H "Content-Type: application/json" \
     -d '{"numbers":["+255712345678","+255754000111"],"message":"Habari!","delay_seconds":3}'

curl -X POST .../bulk -d '{"messages":[{"to":"+255712345678","message":"Hi Amina"},{"to":"+255754000111","message":"Hi Juma"}]}'
```

## API
| Method | Path | Notes |
|---|---|---|
| GET | `/ping` | no key needed, health check |
| GET | `/status` | queue size and sent/failed counts |
| GET | `/messages?limit=50` | recent messages with status/error |
| POST | `/send` | `{"to","message","sim"?}` |
| POST | `/bulk` | `{"numbers":[...],"message"}` or `{"messages":[{"to","message"}]}`, optional `delay_seconds`, `sim` |
| POST | `/cancel` | drop everything still queued |

Send the key as `Authorization: Bearer KEY` or `X-API-Key: KEY`. `sim`: 0 = SIM 1, 1 = SIM 2.

## Things to know
- **Android's safety limit:** when an app sends more than ~30 SMS in 30 minutes, Android shows a
  "sending many messages" prompt. Tap **Allow / Always allow** (keep the phone unlocked the first
  time), otherwise messages fail. For ~100 customers expect to see it once.
- The default pause between messages is 3 s (100 messages = about 5 minutes). Your SIM's normal SMS
  charges / bundle apply.
- Messages longer than 160 characters (70 with emoji or accents) are split and billed as several SMS.
- Anyone on the same Wi-Fi who knows the key can send through your SIM. Don't share the key; use
  *Generate new API key* if it leaks. Don't use public Wi-Fi.
- This app is for sideloading. Google Play does not allow apps that hold the SEND_SMS permission.
- SMS only. WhatsApp can't be sent through this.
