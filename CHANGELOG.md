# Memories changelog

## v0.17.0

- **Pictures from your computer no longer fill up Photos** (reported 2 January). The folders Ripple keeps on this phone now have their own group in Albums, "From your computer", with their subfolders inside. Search still finds them, after your own photos
- Want them in Photos after all? Switch it in the menu or in Settings, "Computer pictures in Photos"
- **Any album can be kept out of Photos**: open it and choose "Keep out of Photos" in the menu. Its videos leave the Videos tab too
- Free up space leaves computer pictures alone, because deleting one on the phone also deletes it on the computer

## v0.16.0

- **QR codes in a photo can be tapped** (asked for 2 January). Open a photo and any QR code in it is outlined, with a label that says where it leads. Tap the code to open the page; tap the label to see everything in it, copy or share it
- Also for Wi-Fi (join the network or copy the password), phone numbers, messages, email, places, contacts, two-factor keys and plain text. Several codes in one photo work too
- Codes are read on the phone, offline, and nothing is opened until you tap

## v0.15.0

- **Cropping with corners** (reported 30 December): the whole picture stays in view and you drag the corners and sides of what you keep, move it, or pinch it. Free, or a fixed shape. Turning, mirroring and straightening are in the same place, and what you cut out is saved with exactly its own pixels
- **The video editor is easier and in your colours.** It follows your look, light or dark. Every tool is always in the same place; Start here, Split, End here and Delete are buttons of their own; a single video can be trimmed by its ends right away; volume and music are together under Sound
- **Screen recordings have the right shape** (reported 30 December). Clip mode kept the shape of the moment you turned it on, so clips of an upright phone could come out sideways, small and between black bars. Turn the phone and the next clip has its new shape, and so does a recording you only just began. If you turn the phone in the middle of a longer recording, the screen is shown whole
- The Stop button is there from the first second. It was folded away behind the "recording started" message
- **Notifications while recording**: Android 15 and later hide what they say as soon as the screen is recorded. The Record tab now explains it and takes you to the setting that turns it off
- The Record tab shows which picture size and detail are chosen from the start
- **Every question and name box follows your look.** Many of them had stock purple buttons, and stayed light in the dark looks

## v0.14.0

- **A new video editor** (reported 25 December). The picture stays in view while you work, and every change shows in it at once, also when the video is paused: brightness and the other sliders used to be applied late or not at all until you pressed play. What you see is what is saved, because both are drawn by the same code
- **A real timeline**: it runs under a fixed playhead, pinch it for detail, tap a clip and pull its ends to trim, split anywhere, and delete, duplicate or move clips. Undo and redo for everything
- **What was missing**: speed (0.25 to 4 times) and volume for each clip, rotate and flip, exposure, highlights, shadows, tint, sharpness, vignette and fade, 11 filters with a strength, crop to common shapes with straighten and zoom, any number of texts with their own time, place, colour and style, music you can hear while editing, fades from and to black, and saving the current picture as a photo. Hold the picture to see the original
- **Works with Wayfinder's Safe folder** (reported 24 December): photos and videos from it can be edited here, in the photo editor, in Studio and in the video editor, and are saved back into the Safe folder, never in the gallery
- **Privacy fix**: a video played from the Safe folder left a readable copy in the player's streaming cache and its place in the "Continue watching" list. Neither happens any more, and what was left there is removed. Screenshots are blocked while something from the Safe folder is open
- Edited photos are saved at up to 4096 pixels; they used to be made smaller, to 2048
- When the Safe folder is locked, anything from it that is still open in Memories is covered within seconds. What you were editing is kept until you unlock it
- Back closes an open menu again. On Android 13 and later it did nothing

## v0.13.0

- **Move to Safe folder**, in the photo and video viewer, for a selection, and in the video library. Wayfinder (0.10.0) encrypts them and takes them out of the gallery
- **The video editor can save over the original.** It checks the edited video first and puts the original back if anything goes wrong
- **Fixed: recordings that couldn't be stopped.** The recorder always answers the floating button with what it is really doing, stops and says why when Android's encoder fails or the phone is full, and can't hang while saving

## v0.12.0

- Opening the search puts the cursor in the box with the keyboard up, and new matches appear within a couple of seconds while photos are still being read
- Pinching a photo works even when your first finger had already started to move it sideways, and a quick flick up or down closes it. The video seek bar always jumps to the right place, also right after a video opens
- **Search marks the words in the photo.** Open a photo you found by its text and the words are outlined, with the rest dimmed. The marks zoom with the picture, and the magnifier button at the top hides them. In the list, each photo shows the line that matched
- **It finds much more text.** Big photos are now read in full size parts as well as whole, so small print is no longer lost. All photos are read again for this, in the background; what was read before stays searchable meanwhile
- **It forgives reading mistakes.** Letters that look alike (0 and O, 1 and l, 5 and S, rn and m), accents and a wrong letter in a longer word no longer hide a photo. You can mix text with an album, month or file name, like "receipt december"
- Best matches come first, or switch to date order. The search says how many photos have been read, which one is being read now and why it is paused
- Photos that haven't been read yet are finished while the phone charges and isn't being used. Before, they were only read while Memories was open

## v0.11.0

- Search finds words in your photos: signs, receipts, menus, notes and screenshots. Memories reads the text on this phone (nothing is sent anywhere), a few photos at a time while it's open, and pauses on low battery or in battery saver. Settings has a switch and shows how far it has got
- Details (ⓘ) on a photo shows the text found in it, ready to select or copy
- Beacon can find photos by the words in them too
- Double-tap a word in any text box to select it, like everywhere else on the phone. Before, a double tap only moved the cursor

## v0.10.2

- **Photos and videos on your computer say so.** Anything opened from a computer through Ripple or Wayfinder shows a bright "On your computer, not on this phone" tag under the title, in the photo viewer and the video player, so it is never mistaken for something saved on the phone
- **Clip mode uses far less battery with the screen off.** While the phone sleeps there is nothing new to keep, so the recorder stops encoding until the screen comes back on (it used to keep re-encoding the last picture several times a second the whole time). A clip being saved still finishes
- Fixed a possible crash starting a screen recording or clip mode when the phone was busy: Android could close Memories if the recording notification came up a moment late. If Android refuses, it now says so instead

## v0.10.1

- Saving an edited video keeps going while you use other apps, with the percentage in a notification. Before, Android paused the export soon after you switched away
- Fixed the video editor closing when you saved a high quality video: its preview kept up to 128 MB of the video in memory, on top of the viewer behind it and the export. It now keeps at most 40 MB like the viewer does. The filmstrip and Auto enhance also read small frames instead of full-size ones, which is quicker

## v0.10.0

- **No more running out of memory when swiping through videos.** Only the video you are looking at is loaded; the ones beside it show a still picture until you land on them, and each player holds far less video in memory. Tested with 40 back and forth swipes through long 1080p clips with memory staying flat
- **Save the last few seconds now.** Clip mode has a new main button, Save the last N seconds now, which keeps what just happened and carries on watching. Start a clip with the last N seconds is still there for when you want to keep recording from that point. Both are also on the notification
- The clip buffer has a size limit as well as a time limit, so a busy screen can never fill the phone's memory
- Videos are no longer covered by the bottom bar or the strip of thumbnails: Favourite, Share, Edit and Delete are in the top bar, and only the slim scrubber sits at the bottom. The strip of thumbnails under photos is now off by default (Settings, Show a strip of thumbnails under photos)

## v0.9.4

- Fixed the thin bright horizontal lines across the moving background: the strips of light were drawn overlapping by a pixel, so every strip edge showed. They now meet exactly and fade smoothly

## v0.9.3

- Rows that scroll sideways (chips, filters, tabs) now fade at the edge where there is more, show a small arrow you can tap, and nudge once when first shown, so it is clear there is more to scroll to

## v0.9.2

- Recordings started from the Record tab capture the whole screen again. Android's prompt was opening on "A single app", which records only one app's window and leaves everything else black, so recordings of calls came out almost entirely dark. Now it offers only the entire screen, as recording from the tile or the Launcher button already did. Checked with three clips over three different apps: each is its own, bright and complete

## v0.9.1

- The moving background holds still while Battery Saver is on, so it uses next to no power then. It still changes with what the app is doing

## v0.9.0

- The picture frames drifting in the background hold your own photos: the newest, or your favourites in Favourites. While the screen is being recorded a red light blinks
- The background answers your finger: a tap sends rings out and pops what it lands on, and dragging or scrolling leaves a wake and stirs the scene. Saving, adding, deleting and finishing things send a wave of colour through it, and an error gives a red shudder
- Back from a photo or video opened from a Wayfinder or Ripple computer folder returns to that folder, and opening Memories afterwards shows your library instead of that photo again
- The strip of pictures under a photo from a folder shows real thumbnails, including computer files (the computer's own small previews) and frames from videos
- The animated background now has a picture of its own behind everything: photo frames drifting up. It is faint, so text stays easy to read
- Aqua changes far more through the day: a rose dawn, gold sunrise, turquoise morning, deep azure noon, warm afternoon, orange sunset, violet dusk and a real dark night with the moon shimmering through the water and glowing plankton. Now and then a cloud passes over and the light dims
- Super's space changes with the time of day too: a dark night with brighter stars, a rose dawn, teal morning, cobalt noon and a red and amber sunset
- Opening the app no longer sprays a burst of fast symbols across the background; celebrations are a gentle lift of a few symbols, and only for something you just did

## v0.8.0

- The background follows the tab: hearts in Favourites, film symbols in Videos, and in Record a red heartbeat while the screen is being recorded (amber while clip mode only keeps the last moments). Each saved clip gets a burst

## v0.7.4

- Pictures from a computer through Ripple show a rough preview almost at once, then two sharper ones, while the full picture downloads with a progress bar

## v0.7.3

- The symbols drifting in the background are smaller and fainter so they no longer crowd text; selected segments and chips are readable in every look (including Super); the warning banner at the top has a solid backing so its text is easy to read

## v0.7.2

- The animated background is now drawn directly on the screen at full sharpness instead of a small picture stretched up, so it is smooth and no longer looks pixelated; the grain over it is much subtler, and long tab names (like Feedback) shrink to fit instead of being cut off
- A Sort button on the Photos toolbar, so the sort options are easy to find
- Favouriting or deleting a photo opened from Wayfinder no longer crashes; it is matched to your library, and you are told if it isn't in it
- Back from a photo or video opened from another app closes Memories completely and returns you to where you were
- A smoother scroll handle that no longer jumps around
- Pictures from a computer (Ripple) are read once instead of three times, show a real progress bar with speed and time left, and appear rough-to-sharp in quick passes

## v0.7.1

- Screen recorder: the capture prompt is now limited to the entire screen (Android's default "A single app" mode records only one window and leaves everything else black), and recordings are tagged with standard video colours, so they no longer come out far too dark

## v0.7.0

- Cinema is now part of Memories. The Videos tab is Cinema's full video library and player (resume, gestures, subtitles, speed, picture-in-picture, network streams, casting, the editor), the Record tab is the screen recorder with clip mode, and everything Memories did before is unchanged
- The Launcher's floating button, the recording tile and the notification all control the recorder here now, and your videos and recordings stay where they were
- Opening a video from another app plays it in the full player; opening a photo or video from a folder in Wayfinder or on a computer shows that whole folder to swipe through, with the file name and position at the top
- Cinema's settings are in Memories' Settings under Playback, Touch controls, Subtitles, Editing and Library

## v0.6.2

- At night the animated background gets a stronger wash, so text stays easy to read on dark scenes

## v0.6.1

- Each app's animated scene now has its own drifting symbols (maths signs in Abacus, notes in Echo, arrows in Wayfinder and so on), and the scene is a little clearer while text stays easy to read
- Animated backgrounds reworked after your report: they are drawn at a higher resolution and smoothly at 24 frames a second without slowing the app down, and no longer show horizontal lines

## v0.6.0

- Opens a whole folder from Wayfinder to swipe through, with Back returning to it
- Every app window now has the animated scene behind it, in the app's own colour (for example orange water in Abacus, green in Pulse, purple in Scribble), following your Aqua, Bliss or Super look and the real sunrise and sunset. Motion Reduced shows a still picture and Off turns it off
- Help buttons (?) explain the more confusing settings

## v0.5.19

- Fixed a gap above the keyboard in screens with a bottom tab bar: the tab bar now steps aside while you type, so you can see what you are writing

## v0.5.18

- Fixed tapping a playing video never bringing the controls back (the tap used the controls state from when the video started)
- Fixed Memories reopening on a photo you had just deleted: the deleted photo is now removed from the open viewer's list as well

## v0.5.17

- Studio remembers your brush size, reach and colour

## v0.5.16

- New setting: how long a slideshow shows each photo

## v0.5.15

- Studio, the layered editor with magic wand, lasso, cut-outs, transparency, text, shapes and blend modes, now has its own button in the photo viewer instead of hiding inside Edit

## v0.5.14

- New settings: photos per row, keep the screen on while viewing, and Studio remembers PNG or JPEG
- Text size and accent colour chosen in Control Room now apply here
- New Rotate with the phone switch in Settings. Rotates by default

## v0.5.13

- Studio now has a lasso, paint bucket, shapes, colour picker, grow and shrink selection, blend modes, merge down and 24 steps of undo
- Studio Adjust: brightness, contrast, colour, warmth, black and white, sepia, invert and blur on a layer or just the selected part
- The Studio undo button now lights up as soon as there is something to undo, and the tool panel scrolls so the picture stays visible

## v0.5.12

- New Layers editor: magic wand, box select, brush, eraser that leaves see-through areas, cut a part out onto its own layer, move, resize and turn layers, add photos and text, save as PNG with transparency
- Replace the original from either editor, with a question first (saving a copy is still the default)
- Loading screens now say what they are doing

## v0.5.11

- My albums: make your own albums from any photos (select photos › Add to an album); one photo can be in as many albums as you like. Rename or delete an album from its ⋮ menu; the photos themselves are never touched
- Import albums from Google Photos: in the Albums tab ⋮ menu, pick the Takeout .zip you downloaded from Google and Memories makes an album for each of yours, matching photos already on this phone by file name

## v0.5.10

- On this day can be switched off: Settings › Photos, or Hide On this day in the ⋮ menu
- Arrange photos by Newest first, Oldest first, Name A to Z, Name Z to A or Largest first; the name and size sorts show one plain list with no dates (Settings › Photos)

## v0.5.9

- Free up space (in the ⋮ menu): finds exact duplicate photos and videos (keeping the first), videos over 100 MB and screenshots older than a month, with how much each frees. Pick what to clear and it goes to the Trash, so you have 30 days to change your mind
- Fixed a crash when moving around with arrow keys or Tab (a keyboard or remote) while a screen was closing

## v0.5.8

- Lighter on the battery: in the Super look the drifting sparkles settle after a few seconds without a touch (the next tap wakes them), so a screen you're reading no longer redraws 25 times a second

## v0.5.7

- Changing the look in Control Room now restyles this app's widgets straight away, with no refresh or restart

## v0.5.6

- Widgets: choose the title colour in each widget's settings (automatic, white, dark, Aqua blue, Super pink or gold), on top of the background looks

## v0.5.5

- Drag to select: hold a photo, then slide across others to select them all at once; the grid scrolls when you reach the edge
- Widgets can now match your look: new Bliss blue and Super neon backgrounds, and “Match my Wonderdesk look” follows whatever Control Room is set to

## v0.5.4

- Fixed a crash when tapping a thumbnail in the viewer's filmstrip
- Fixes from a full round of stress testing on every screen

## v0.5.3

- Built-in video player: videos play right in the viewer with the same glass controls as Cinema (gel play button, ±10 s, scrubber, speed, loop, mute, fill screen), and pause when you swipe away
- The photo viewer follows your look: glass title bar and action dock in Aqua, Bliss, Dark Bliss or Super, with a themed background instead of plain black
- Filmstrip of thumbnails under the photo to jump around, and the status and navigation bars hide with the controls
- Swipe a photo up or down to close it; pinch zooms around your fingers, and at the edge of a zoomed photo a swipe goes on to the next one
- Camera apps can open their newest shot in Memories (the thumbnail in the corner of the viewfinder), and Back goes straight back to the camera; over the lock screen only your latest shots are shown
- Pixel Camera only opens Google Photos. With Google Photos turned off, Settings › Open from Pixel Camera makes its thumbnail open Memories instead
- New home-screen shortcuts: hold the Memories icon for Newest photo and Favourites
- On this day: photos from today's date in earlier years at the top of your timeline
- Trash: see everything deleted in the last 30 days, restore it or delete it for good
- Pinch the photo grid to make pictures bigger or smaller, and drag the handle on the right to fly through years of photos by month
- Pull down to refresh, copy a photo to the clipboard from Details, and edit videos in Cinema
- Tap the tab you're already on to glide back to the top of its list
- Switches Android greys out as a “Restricted setting” are now explained: the guide walks you through unlocking them in three clear steps, and keeps showing them until the switch is really on (before, on Android 15 and newer it could hide the only hint)
- New Photo frame widget: On this day, favourites, recent photos or one album, changing every 30 minutes to once a day; tap to open the photo or show the next one, with an optional caption
- Nothing required stays hidden: if Android is blocking something the app needs, a slim banner says what and takes you straight to the switch, and Settings › Permissions and access lists everything with its state

## v0.5.2

- Double-tap zoom animates smoothly and panning stops at the photo's edges
- Smoother everywhere: new screens, tabs and Settings ease in instead of snapping, and buttons, tabs, chips and switches give a light tap you can feel (following your phone's touch-feedback setting)
- Android's predictive back: the back gesture shows a live preview of where you're going
- Super look: tap sparkles now match Bliss Player: soft glowing sparks with trails, drifting rainbow colours and a faint aurora, instead of big solid circles

## v0.5.1

- Thumbnails you've already seen appear instantly when you scroll back, and fast flings no longer pile up work
- Much faster and smoother: the app is now built optimised (the way Play Store apps are), so screens open quicker, scrolling is fluid and the APK is about a quarter of the size
- Screens and lists no longer decode pictures on the main thread, and skip redrawing parts that didn't change

## v0.5.0

- New icon
- The photo grid fits more photos across in landscape
- Works properly in landscape: tabs move to a rail at the side so the content keeps its height, and screens that ran out of room now scroll
- If the app ever crashes it says so next time it opens and offers to send a report (only the error, app version and phone model, with file names and links removed). Turn on automatic sending in Control Room › Wonderdesk
- Lists can no longer crash when two items share a name

## v0.4.0

- Setting a photo as your wallpaper no longer throws you out of the photo you were looking at
- Set as wallpaper falls back to other apps if the system cropper isn't available
- If the app ever crashes or freezes, a report goes to Control Room so it can be shared and fixed
- App icon art is larger and fills its tile without being cut off

## v0.3.1

- App icon redrawn so nothing is cut off: round icons fill the space, the rest sit on an Aqua tile
- Smoother and lighter on the battery: the window background no longer animates, tap effects sleep until you tap, and nothing ticks while the app is in the background
- Opening the app no longer waits on Control Room to read the suite look

## v0.3.0

- Timeline, albums, favourites and videos for every photo on the phone
- Viewer with zoom, slideshow, details and map
- Editor: crop, rotate, adjust, filters and markup
