# Get started with Cap Flix

This guide takes you from nothing to playing your own movies on your phone. It takes about an hour, most of it waiting for Jellyfin to scan your library.

## The short version

1. Install Tailscale on your PC and on your phone, and sign in to both with the same account.
2. Download the Cap Flix code.
3. Install Jellyfin on your PC, create your account, and point it at your movie and TV folders.
4. Build the APK in Android Studio.
5. Install the APK on your phone.
6. Open Cap Flix.
7. Enter your PC's Tailscale name and your Jellyfin login.
8. Watch your movies.

The sections below explain each step and how to check that it worked.

## What you need

- A Windows PC that stays on while you watch, with your movies and TV shows on it.
- An Android phone with Android 8.0 or newer and a 64-bit ARM processor.
- An account with a sign-in provider that Tailscale supports, such as Google, Microsoft, Apple or GitHub.
- Free disk space for Android Studio and the build.

## 1. Install Tailscale on the PC and the phone

Tailscale builds a private network, called a tailnet, out of your own devices. Each device gets a name and an address that starts with `100.`. Your phone reaches your PC on this network from anywhere, and you never open a port on your router.

1. Go to [tailscale.com](https://tailscale.com) and select **Get Started**. Sign in with your provider account.
2. On the **Welcome to Tailscale** page, select **Personal use**.
3. On the **Let's add your first device** page, select **Windows**. Run the installer and sign in with the same account.
4. On the phone, install **Tailscale** from Google Play, sign in with the same account, and turn it on.

To check your work, open the [Machines page](https://login.tailscale.com/admin/machines). Both devices are listed.

Tailscale offers a free Personal plan. Check the [pricing page](https://tailscale.com/pricing) for the current limits.

### Keep the PC reachable

Two settings decide whether the PC is still reachable when you are away.

- **Unattended mode.** By default, Tailscale on Windows disconnects when you sign out or restart the PC, and stays off until someone signs in again. Follow Tailscale's guide, [Keep Tailscale running when I'm not logged in to my computer](https://tailscale.com/docs/how-to/run-unattended).
- **Key expiry.** Every device signs in with a key that expires after 180 days by default. When it expires, the device stops passing traffic. On the Machines page, find the PC's row, open the menu at the far right, and select **Disable Key Expiry**. Do this only for devices that you trust and control.

### Find your PC's name and address

The Machines page lists each device by name and address. Names work because MagicDNS is on by default. You can also run this in PowerShell on the PC:

```powershell
tailscale ip -4
```

You can use either the name (for example `my-pc`) or the address (for example `100.64.12.34`) in Cap Flix.

## 2. Download the Cap Flix code

Either of these works.

- **With Git.** Run this in PowerShell, in the folder where you keep projects:

  ```powershell
  git clone https://github.com/dcappillo/cap-flix.git
  ```

- **Without Git.** On the [repository page](https://github.com/dcappillo/cap-flix), select **Code**, then **Download ZIP**. Extract the ZIP.

## 3. Set up Jellyfin

Jellyfin is the server. It reads your folders, matches files to titles, and downloads artwork. The [Set up Jellyfin](../README.md#set-up-jellyfin) section of the README covers each part:

1. Name your files the way Jellyfin expects.
2. Install Jellyfin.
3. Run the setup wizard. Create a user, then add your movies and TV folders as libraries.
4. Turn on hardware conversion (optional).
5. Allow Tailscale and your home network through the Windows firewall.

Keep **Allow remote connections** on in the wizard, because Tailscale connections count as remote.

To check your work, open `http://localhost:8096` on the PC. Your titles appear with artwork.

## 4. Build the APK

1. Install [Android Studio](https://developer.android.com/studio).
2. Select **File > Open** and choose the Cap Flix folder. Let Gradle sync.
3. Select **Build > Build App Bundle(s) / APK(s) > Build APK(s)**.

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

## 5. Install the APK on the phone

1. Copy `app-debug.apk` to the phone, by USB cable, cloud storage, or any file transfer you like.
2. Open the file on the phone.
3. Android asks you to allow installs from the app that you opened the file with. Allow it, then select **Install**. The wording varies by phone.

You do not need developer mode for this. Developer mode matters only if you want to run the app straight from Android Studio over a USB cable. In that case, turn on **Developer options** on the phone, turn on **USB debugging**, connect the cable, and select **Run**.

## 6. Test the connection before you open the app

This test takes the app out of the picture, so a failure points at the network or the server.

1. On the phone, turn off Wi-Fi so that it uses mobile data.
2. Make sure Tailscale is on.
3. In the phone's browser, open `http://my-pc:8096`, with your PC's name in place of `my-pc`.

The Jellyfin sign-in page appears. If it does not, see Troubleshooting.

## 7. Open Cap Flix and sign in

1. Open Cap Flix.
2. Enter your server address, for example `http://my-pc:8096` or `http://100.64.12.34:8096`.
3. Enter the Jellyfin username and password from step 3.

Cap Flix accepts plain `http` only for Tailscale addresses, your home network, and the phone itself. Any other address must use `https`. The app stores a sign-in token and never your password.

## 8. Watch your movies

Pick a title and select **Play**. To change quality, see [Streaming quality](../README.md#streaming-quality).

## Troubleshooting

| What you see | Likely cause | What to do |
| --- | --- | --- |
| The browser test in step 6 times out. | Tailscale is off on the phone or the PC, Jellyfin is stopped, or Windows Firewall blocks port 8096. | Turn Tailscale on for both devices. Confirm that the Jellyfin service is running. Add the firewall rule from the Jellyfin setup. |
| The name does not load, but the address does. | The name differs from what you typed. | Copy the name from the Machines page, or use the `100.` address. |
| It worked for months, then stopped. | The key expired. | Turn off key expiry for the PC. To get back in, run `tailscale up --force-reauth` on the PC. |
| It stops after the PC restarts. | Tailscale waits for someone to sign in to Windows. | Turn on unattended mode. |
| "Use your Tailscale address or an https address." | The address is a plain `http` address outside a private network. | Use the PC's Tailscale name or address. |
| "Can't reach (address). Is Tailscale on and Jellyfin running on the PC?" | Tailscale is off, Jellyfin is stopped, or the firewall blocks it. | Work through the browser test in step 6. |

To test the connection itself, run this in PowerShell on the PC, with your phone's name in place of `my-phone`:

```powershell
tailscale ping my-phone
```

A reply means the two devices can reach each other, so the problem is in Jellyfin or the firewall. No reply means Tailscale is off on one of them.

## Keep it private

- Do not turn on Tailscale Funnel for Jellyfin. Funnel publishes a service to the whole internet.
- Do not forward port 8096 on your router. Tailscale makes it unnecessary.
- Use a strong Jellyfin password.
