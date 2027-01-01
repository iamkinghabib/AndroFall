# Androfall for Android

**Created by [Habibur Rahman](https://github.com/iamkinghabib)**,
built with Muse. Androfall is Habibur's creation — his idea and
direction, built for his phone first, then opened up for everyone.

**Talk, it clicks.**

**Who it's for:** people who cannot easily tap/swipe/type — disabled
users who need fully hands-free phone control — and anyone automating
their own repeated phone work by voice. Steady-pointer tolerance,
spoken status, high-contrast labels, reduced-motion respect, custom
shortcut phrases (one short phrase = a whole workflow), a privacy
exclude list, and a learned map of your apps are built in.

> **Androfall** = Android + Freefall, named by Habibur Rahman. The package is
> now `com.iamkinghabib.androfall`, so 0.0.10 installs as a **fresh app beside
> the old Freefall**: paste your Gemini key again, turn the permissions
> on again, then uninstall the old Freefall.

Everyone is building voice + screen agents for PCs. This is the same idea for
**Android**, following the design of the open-source desktop
[Freefall](https://github.com/walidboulanouar/freefall) by Walid Boulanouar
(MIT): a small **mouse-cursor companion** that lives over whatever app you're
using and **listens all the time** while it's on. Just **speak** a command —
*"Open Facebook"*, *"Scroll down and tap the first video"*, *"Type hello and
send it"* — your words appear **live beside the companion** as you talk, the
companion **flies to the spot** it is about to tap, and Androfall performs **one**
action at a time, looking again after each. Up to 30 steps per command —
simple ones (home, back, open an app, scroll, type, again, play music,
open YouTube/Google and search, flashlight, volume) run instantly on
the phone with no Gemini round-trip. Coughs, filler words and background
talk are ignored silently — and while game/media audio plays through the
speaker the listening bar rises above it, so only a clearly louder close
voice is treated as a command; only clear commands act, and each new command
replaces the old one. It talks back briefly ("Done"), then the cursor
returns to its rest spot and listening resumes. Tap the cursor to
pause/resume listening, drag it anywhere, long-press it — or say *"stop"* —
to close.

No Shizuku, no root, no PC. Just Android's built-in Accessibility service for
eyes and hands, a foreground-service overlay companion for voice, on-device
speech recognition ([Vosk](https://alphacephei.com/vosk/), Apache-2.0,
en-us-0.22-lgraph English model bundled in the APK — the APK is large on
purpose, so words appear instantly beside the companion with zero
network), and your own free Gemini API key as the planning brain. The ears
work as a pair: on-device grammar recognition gives instant words, Gemini
speech-to-text verifies non-trivial commands within a ~1.5 s budget, and
Gemini Live is only a fallback when on-device recognition is unavailable.

Behaviour and wording follow upstream Freefall; the logo (purple-to-light-blue
drop), colours and companion mark are Androfall's own. Where a
decision exists in the upstream repository, this app follows it. Forced differences, only where Android/HyperOS/Gemini-only
requires: always-listening companion instead of menu bar + hold-to-talk
shortcut; accessibility taps instead of mouse/keyboard; tap/long-press the
companion and voice "stop" instead of Esc; Gemini-only model picker instead
of multi-provider; on-device Vosk ears instead of desktop local Whisper;
no continuous screen streaming (slow mobile data / free key).

> **Credit:** Android-agent ideas (instant search routing, set-of-mark
> vision, settle detection, key vault, QS tile, kill switch) adapted
> from [Skyfall](https://github.com/MuhammadAashirAslam/Skyfall) and
> [SkyPilot](https://github.com/nawalmnit/SkyPilot) (both MIT).
> Behaviour and design language adapted from
> [walidboulanouar/freefall](https://github.com/walidboulanouar/freefall)
> (MIT License — see [LICENSE](LICENSE)), re-thought for Android:
> always-listening cursor instead of a menu bar / hold-to-talk shortcut,
> accessibility taps instead of a mouse, and payloads sized for slow mobile
> data and a free Gemini key. **Not affiliated** with OpenAI, ChatGPT,
> Skydive, or the desktop Freefall project.

## Features

- **Always listening** while the companion is on — no wake word, no
  tap-to-talk. Your words appear live beside the companion as you speak.
- **Instant local commands** (no network): open any installed app by
  name, home, back, recents, scroll, type, play music, YouTube/Google
  search, flashlight, volume, stop.
- **Screen tasks with Gemini**: "scroll down and tap the first video" —
  it looks at the screen, flies to the spot, taps/types/scrolls, looks
  again, up to 12 steps, and talks back briefly when done.
- **Paired ears**: bundled on-device Vosk model (instant words, works
  offline, grammar constrained to real app names) + Gemini
  speech-to-text verification inside a ~1.5 s budget.
- **Music/game safe**: background music, lyrics and game audio are
  never treated as commands; with earbuds the phone mic hears only
  you, through the speaker echo cancellation picks your close voice.
- **Phone mic + headset**: phone mic always primary without forcing
  Bluetooth SCO (TWS music stays hi-fi); BLE/wired/USB headset mics
  are captured concurrently where Android allows.
- **Safety gate**: delete/pay/send/uninstall taps need your spoken
  "yes"; password and payment screens stop it outright.
- **Model auto-switching**: a busy/timed-out Gemini model is swapped
  automatically and the working model is kept.
- Quick Settings tile, double-press Volume Down kill switch, activity
  log with copy/share, Shazam-style Home circle with pulsing rings.

## Permissions

Androfall asks only for what it uses, each explained in Setup:

- **Accessibility** — its eyes and hands: reads the screen, taps,
  types, scrolls.
- **Display over other apps** — the floating companion cursor.
- **Microphone** — always-on listening while the companion is on
  (Android shows the mic indicator; tap the cursor to pause).
- **Notifications** — Pause/Stop controls while listening.
- **Battery: no restrictions + Autostart** (Xiaomi/HyperOS) — stops
  the system killing it in the background or inside games.
- **Bluetooth connect** — identifies a connected headset mic; the
  phone mic works without it.

No Shizuku, no root, no PC.

## How it works

1. **Press Start** in the app. Androfall steps aside and the small cursor
   appears at its rest spot near the bottom-centre of the screen. From
   then on it is **always listening**, with the Gemini Live connection kept
   warm so there is no reconnect delay per command. No key yet? **See it
   work first** in the app runs a dry-run demo that touches nothing.
2. **Speak a command** whenever you like, while looking at the app you want
   it to act on. Your words are **transcribed live beside the cursor** while
   you talk (Gemini Live API, with a compressed-chunk fallback if interim
   words don't arrive). Partial transcripts are checked while you speak:
   a complete instant command starts as soon as it is complete. Voice
   detection runs on the phone: silence is discarded locally and never sent
   anywhere (no API cost); only actual speech is sent to Gemini, compressed
   so slow 4G can carry it. This does not use Android's built-in speech
   recognition, so it works on phones without a Google speech service.
3. **Watch the cursor fly** to each target and tap it. The text beside the
   cursor shows what it is doing. Listening pauses while Androfall speaks
   or acts, then resumes by itself and the cursor returns to rest.
   **Tap the cursor** to pause/resume listening, **drag it anywhere**
   (the dropped spot becomes its rest spot), **long-press it** or say
   *"stop"* to close everything.

Actions the agent can choose, one per step: open an app by name, tap an
element or a screen position, long-press, type into a text field, scroll,
Back / Home / Recents, wait, ask you a question, or report done.

**Safety:** Androfall stops outright on password and payment screens, never
types secrets, and asks for a spoken "yes" before a tap that would delete,
pay, or transfer money. While the cursor is on it hears everything you say
near the phone and treats speech as commands — pause it (tap the cursor) or
close it (long-press / say "stop") when you're talking to people, on a
call, or done.

## Setup

1. **Install** `Androfall-0.0.15.apk` (Android 11 / API 30 or newer). If you had the previous build, install **over** it — do not uninstall — and your saved API key
   carries over.
2. **API key(s) — your own**: paste any key into **Model → Add API
   key**. Androfall tests/scans it against the real provider endpoints
   and detects the category itself: Google Gemini, OpenAI (ChatGPT
   API), Anthropic Claude, DeepSeek, OpenRouter, Groq, Mistral,
   xAI Grok, Together, Qwen (Alibaba), Kimi (Moonshot), or a custom
   OpenAI-compatible base URL for anything else. Add several keys —
   one per provider or more. Keys are stored only on your phone in
   the Keystore vault and sent only to their own provider. Never
   share your key. **Keys must be your own** — Androfall never
   bundles, grabs, or uses shared/leaked keys. The **Get a free API
   key** links in Model open the official free-key pages (Gemini AI
   Studio, Groq, OpenRouter, Mistral, DeepSeek) so you can create
   your own.
3. **Pick a model**: no models show before a key tests correct. After
   it validates, only that provider's models appear — whatever your
   key actually unlocks (free account, free models; premium,
   premium models) — working ones only, ranked best/most reliable
   first, vision models above text-only. You never type a model name.
4. **Permissions** (the app walks you through each with a checklist):
   - **Accessibility** — Androfall's eyes and hands. Find **Androfall**
     (usually under *Installed apps*) and switch it on.
   - **Display over other apps** — lets the cursor float over other apps.
   - **Microphone** — so you can command it by speaking.
   - **Notifications** — Talk / Stop controls while the cursor is on.
5. Press **Start Androfall** and speak.

### If the Accessibility switch is greyed out

Android 13+ blocks Accessibility for apps installed outside an app store
("Restricted setting"). This is normal for a sideloaded APK, not a bug:

1. Try to switch Androfall on in Accessibility once, and dismiss the
   "Restricted setting" message.
2. Long-press the Androfall icon → **App info** → **⋮** (top right) →
   **Allow restricted settings**, and confirm with your PIN/fingerprint.
3. Go back to Accessibility and switch Androfall on.

On Xiaomi/HyperOS, also allow **Autostart** for Androfall and set its battery
saver to **No restrictions** (App info → Battery), or the system may kill the
cursor in the background.

## The brain (many APIs, failover)

Saved APIs: Gemini, OpenAI, Claude, DeepSeek, OpenRouter, Groq,
Mistral, xAI Grok, Together, Qwen, Kimi, and custom
OpenAI-compatible endpoints. Each key is auto-detected by testing it
against the provider endpoints (prefix is only a try-order hint),
category-labelled, and given its own live model list. Health is
tracked per API + model (success/failure/timeout/cooldown): the
Model page shows **only working** APIs/models, ranked most
reliable/best first, vision above text-only; dead entries stay
hidden until a retest succeeds. If a model fails, another model
takes over; if a whole API fails (busy/quota/timeout/5xx/bad key),
another saved API takes over automatically, and the working one
sticks. Switches are logged in Activity. Speech-to-text
verification stays Gemini (when a Gemini key is saved) or
on-device only — other providers are the screen brain.

**Automatic model switching:** if a model is busy (503 high demand), out of
quota (429), not available on your key (404), **or simply times out**,
Androfall retries the same request on the next model from your list until
one answers — for live transcription and for agent actions alike. A model
that does not answer is not working, so it is switched; the model that
works then **stays in charge** until it actually fails, and failed models
cool down before being tried again, so it cannot bounce between models
every step. There is no "tap to recover" dead end: after any failure
Androfall returns to listening by itself. Errors are shown in plain words
(busy / quota finished / model not available / timed out / no internet).
The Activity log has **Copy log** and **Share log** buttons so you can send
the exact error, including each timeout and retry outcome.

**Built for slow mobile data:** spoken commands are compressed to AAC
(~3 KB/s instead of 32 KB/s WAV) with silence trimmed, live audio is
batched instead of sent frame-by-frame, screenshots are small and skipped
when the accessibility element list is enough, request bodies are gzipped
where the API accepts it, and timeouts adapt when the link is slow.

The brain sits behind a clean provider interface
([`BrainProvider.java`](src/com/iamkinghabib/androfall/BrainProvider.java)) so a later
version can add other providers — OpenAI, Claude, local models — the way
desktop Freefall does, without touching the agent loop, overlay, or voice
code. Adding one means implementing that interface and registering it where
`OverlayService.brain()` picks the provider.

## Privacy

- Your API key never leaves the phone except to Google's Gemini API, in the
  `x-goog-api-key` header. It is never logged.
- While the cursor is on, the microphone stays open and Android shows its
  mic indicator. Voice detection is local: silence never leaves the phone.
  Each spoken command is sent to Gemini as audio for transcription, and each
  step sends Gemini a screenshot of the current screen plus a list of
  on-screen elements (text, descriptions, positions) so it can decide the
  next action. Don't use Androfall on screens you don't want sent to Google,
  and pause/close it when you don't want it listening.
- Always-listening uses battery (mic + voice detection running, screen on).
  Nothing runs when the cursor is closed: no listening, no screenshots.

## Build from source

Plain Java, zero dependencies, no Gradle. You need JDK 17 and the Android SDK
(build-tools 35.0.0, platform android-35):

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./build.sh
# -> build/Androfall-0.0.12.apk
```

If `release.keystore` exists next to `build.sh` it signs with that (keep it
private; it's git-ignored). Otherwise a throwaway keystore is generated —
fine for trying the app, but updates signed with a different key won't
install over it.

## Credits

- **[Habibur Rahman](https://github.com/iamkinghabib)** — creator of
  Androfall, built with Muse.
- [Freefall (upstream)](https://github.com/walidboulanouar/freefall) by
  Walid Boulanouar (MIT) — original design and companion idea.
- [Skyfall](https://github.com/MuhammadAashirAslam/Skyfall) (MIT) —
  Android-agent ideas: instant search routing, set-of-mark badges,
  encrypted key vault, kill switch, Quick Settings tile.
- [SkyPilot](https://github.com/nawalmnit/SkyPilot) (MIT) —
  Android-agent ideas: event-driven settle waits.
- [Vosk](https://alphacephei.com/vosk/) (Apache-2.0) — on-device
  speech recognition and the bundled English model.
- [Google Gemini](https://aistudio.google.com) — planning brain and
  speech-to-text verification, via the user's own free API key.
- Skydive (desktop voice agent) — guide/show overlay, live correction
  and user-takeover ideas, re-implemented for Android in 0.0.15.
- OpenAI, Anthropic Claude, DeepSeek, OpenRouter, Groq, Mistral,
  xAI, Together, Alibaba Qwen and Moonshot Kimi — optional planner
  providers via the user's own keys; the executing indicator always
  shows which provider the screen is sent to.
- Transition list from the video "10 High Craft Transitions AI
  Won't Do Unless You Ask" (creator unknown — not invented).

## Honest limits

- This is an early build. Always-listening means background speech near the
  phone can still occasionally sound like a command (a clear imperative is
  required, which cuts most of it), and Gemini's step choices and
  phone-maker background restrictions (HyperOS especially) affect how well it
  works on a given phone. If the mic is busy (for example during a call),
  Androfall pauses and says so instead of error-looping.
- Some apps hide their content from Accessibility; the screenshot fallback
  helps, but taps can still miss.
- Free Gemini keys have rate limits; long tasks may hit them (the cursor
  label will tell you). On very slow mobile data a command can still take
  a while — Androfall keeps retrying other models and returns to listening
  by itself instead of getting stuck.

## What's new in 0.0.15

- **Fixed build 2 (same 0.0.15, versionCode 18, installs over):**
  Bangla/Hindi/mixed speech ("Facebook open karo") is heard by the
  brain and never acted on from English on-device garbage — unclear
  speech waits for the brain transcript and replies in his language;
  liquid-glass labels adapt live (dark text on white screens, white
  on dark); no self-pause (label taps/touch no longer pause — only
  his cursor tap/stop); simple human status, faster endpointing,
  ears stay open during thinking, finished tasks release queued
  commands instantly; a new command mid-task replaces it unless he
  says "then/after this/এরপর" (then it queues); ◉ Watching screen
  live indicator shows what app is being seen; repeated same-tap
  loops are blocked and stop honestly; drawer tries its button /
  all-apps intent when the launcher refuses swipes.
- **Fixed build (same 0.0.15, installs over):** opening Androfall
  could crash (`CheckView.setDone` on null) because `onResume`
  refreshed the pages before they were built — every page view in
  refresh is now null-guarded. "Scroll to the left/right side" now
  scrolls horizontally (it fell through to the planner, which only
  knew down/up, and scrolled down); the planner itself now offers
  left/right, must reason about goal + literal direction, a wrong
  scroll direction is blocked and re-planned, and every action's
  result is verified on the real screen (changed / did not change)
  so the brain self-corrects. Whichever API/model the user adds,
  its full brain is used the same way: one rich provider-agnostic
  planner prompt (reasoning protocol, direction/stop semantics,
  safety, recovery, history with result checks, learned map, screen
  tree + screenshot, step budget) sent through each provider's real
  system channel (Gemini `systemInstruction`, Claude `system`,
  OpenAI-compatible system message), streaming with early action
  execution (Claude now streams too), vision where available and an
  automatic text-tree retry for text-only models. The prompt is
  never dumbed down for a weaker model.
- **Speaking language (Setup):** Auto-detect plus Bangla, Hindi,
  English, Urdu, Arabic, Spanish, French, German, Portuguese,
  Russian, Chinese, Japanese, Korean, Turkish, Indonesian, Malay,
  Tamil, Telugu and more. On-device listening is English only
  (said plainly in the app); other languages are heard by the
  brain's speech-to-text in the spoken script, local stop/scroll/
  home/back commands work in Bangla/Hindi/Urdu/Arabic, and status
  + spoken replies come back in his language. The brain is also
  used for screen questions, summarising/reading aloud,
  translating, writing/rewriting dictated text, correcting
  mishearings from context, conversation follow-ups, learned app
  layout, next-step suggestions and error recovery — for every
  provider, degrading honestly (text tree when a model has no
  vision).
- **Live translate + read aloud:** say "live translate this page"
  (any language) on e.g. a Chinese website — screenshot +
  accessibility text go to the brain, the cursor travels block by
  block down the page with the translation beside it and speaks
  it aloud in his chosen language (Bangla on Auto). Scrolling
  re-translates the new part; say stop / pause / continue /
  faster / slower, or tap the cursor. Original page untouched.
  Limits: image/video text via vision where the model supports
  it; fast-changing pages lag one round-trip.
- **Options page** (bottom nav, replacing About): Pause for
  banking, Mode (Drive / Guide — explains, never clicks / Dry-run
  — says what it would do, does nothing / Background — no cursor;
  mode options mirrored from upstream Freefall, credited below),
  Speak replies toggle (on-device voice; live translate always
  speaks when commanded), speaking language, hands-free settings,
  and About/credits. Home bottom now holds only Start / Stop the
  cursor, full width with proper spacing — no merged buttons.
  Layout follows Material 3 guidance (8dp spacing grid, 48dp
  minimum touch targets, 20dp screen margins, 24dp nav icons /
  12sp labels, elevated cards) audited screen by screen in code;
  no emulator was available for a screenshot check, so the
  installed look is Master's to judge. "Go to the app drawer"
  now verifies on screen and retries with a stronger swipe —
  before, one short swipe during the launcher animation failed
  silently while claiming success.
  Every local action (home/back/recents/scroll/open app) is now
  verified against the real screen, retried once where sensible,
  and reported honestly if it did not happen — never assumed.
  Conversation context (last turns) carries across commands for
  natural follow-ups, corrections and questions. The bottom
  action list shows ▶ Executing, ▸ current step, ◷ Queued
  (numbered, all), ✓ Done and ⊘ Skipped, full text wrapped.
  A Freefall-style waveform beside the cursor text shows state at
  a glance: blue bars dancing with the real mic level while
  listening, slow purple pulse while thinking/working, fast
  green wave while replying/speaking (reply text beside cursor),
  flat grey when paused. The bottom action panel is frosted
  liquid glass (translucent, bright rim, blur-behind where the
  OS supports it), not a solid blue pill.
  The reply box beside the cursor is the same frosted glass.
  Research applied from related projects and their users
  (Freefall/Skydive, Skyfall, SkyPilot, Google Voice Access,
  Material 3 — all credited in Options > About): never claim
  done without screen verification (Freefall false-done reports),
  ask before sending/paying/deleting, instant offline local
  commands so it never feels stuck listening, minimal
  permissions, preserve the user's script variant. "Stop" (any synonym) interrupts ANY
  executing/queued/planner task instantly, clears the queue and
  the bottom indicator, mic stays live during execution, and
  pausing by tapping the cursor never leaves a stale
  "Executing: …" under a Paused cursor. The bottom executing
  indicator wraps to full text instead of truncating with "…".

- **Waits for the full sentence:** partial transcripts are now display
  only — Androfall never acts on a keyword mid-sentence. Before, a
  partial that looked like a complete instant command acted after
  350 ms unchanged, so "open the fourth photo in the December twenty
  three" could fire on "photo". Now nothing acts until the utterance
  ends: the silence endpoint is ~1.0 s, and stretches to ~1.8 s while
  the live words look like an unfinished sentence (ends in an
  article/preposition/ordinal/number/month, or an "open the …"
  content sentence). Your live words still show beside the pointer
  the whole time you speak; then it acts.
- **"Open <app>" means exactly that:** opening an app instantly only
  happens when the whole utterance is "open <app name>" and nothing
  after it. A sentence with a determiner, ordinal, preposition, date
  or content noun ("open the fourth photo…") goes to the Gemini
  screen agent with a screenshot — it never launches an app matching
  a noun inside the sentence. Home/back/drawer/scroll stay instant
  as exact short commands; longer sentences go to the agent.
- **Pause for banking:** one tap on Home stops the cursor and
  listening and turns Androfall's own Accessibility service off, so
  a banking app that blocks while accessibility is active can open.
  Nothing is hidden from the bank — Androfall is genuinely off.
  Resume with Start, which routes to Setup to switch Accessibility
  back on.
- **Many APIs at once, auto-detected:** paste any key (Gemini,
  OpenAI/ChatGPT, Claude, DeepSeek, OpenRouter, Groq, Mistral,
  xAI Grok, Together, Qwen, Kimi, or custom OpenAI-compatible base
  URL) and Androfall scans it against the real endpoints, detects
  the category, and only then shows that provider's models —
  whatever your key unlocks. No models before a key validates;
  wrong key = plain error, nothing saved, no fake list. Save
  several keys together, each in the Keystore vault with its own
  ranked model list; the existing Gemini key migrates as the first
  entry, Gemini stays the default. **Get a free API key** links to
  the official free-key pages — keys must be your own; no
  bundled/shared/grabbed keys, ever.
- **Failover + ranked working-only list:** health tracked per
  API+model; model fails → next model, API fails → next saved API,
  working one sticks, switches logged in Activity. Model page
  shows only working APIs/models, best/most reliable first, vision
  above text-only (text-only not used for screen tasks while a
  vision model works); dead entries hidden until retest succeeds.
- **Setup complete goes Home:** the moment setup becomes complete
  (Gemini key + every permission, including returning from system
  Settings or a key test), Androfall moves to Home by itself instead
  of staying on Setup. Opening Setup later by hand is not fought.

- **Understands and does the work, not just fixed commands:** the
  goal stays until it is done and visible — "open Settings, then
  show me this phone's app information" no longer ends after opening
  Settings. The agent infers what you mean (synonyms, your wording),
  searches Settings/menus first (search box + type the thing),
  navigates multi-step (up to 30 steps, screenshot + element tree),
  backtracks when a path is wrong instead of repeating or giving up,
  retries once on brain/parse failures, follows on-screen context
  ("like this" in a game/photo), narrates short status beside the
  pointer, and asks only if truly stuck after searching.
- **Continuous actions:** "continue scrolling unless I say stop"
  (also keep scrolling / scroll continuously / keep swiping up…)
  keeps scrolling at a natural pace while listening stays live —
  "stop" ends it instantly (listening stays on), a new command or
  tapping the cursor also ends it; 10-minute safety limit. Status
  beside the pointer shows "Scrolling… say stop".
- **Explore / training mode, safely:** say "understand this app" and
  Androfall clicks through it one by one learning the screens,
  remembering a local app map (screens/buttons per app) for later
  tasks. Exploring is read-only: it never taps uninstall, delete,
  pay, transfer, send, confirm or other risky buttons, never types
  or long-presses — risky taps are blocked outright while exploring.
  Everywhere else, a risky tap still needs your spoken "yes" first.
- **High-craft transitions + premium polish** (transition list from
  the video "10 High Craft Transitions AI Won't Do Unless You Ask"):
  toggle squash on Setup manual-step toggles; hold-to-confirm for
  removing an API key (release cancels); magnetic lean + haptics on
  the big Home button and primary buttons; tap-pill glide on the
  bottom nav and the model picker's All/Vision/Text selector;
  skeleton handoff while a key is checked, rows landing in its
  place; Test+add API button morphs into staged progress (real
  providers-tried %) then a result button; API "•••" menu grows from
  its tapped origin; model search icon expands into a search field;
  liquid fill rises inside the Home drop on press/while listening.
  Velocity tilt is not used — Androfall has no slider. Consistent
  spacing/typography, soft card shadows, springy animations,
  haptics on key taps, minimal text throughout.

- **Command queue + executing indicator:** give commands one after
  another — they execute in order, not one-and-done. A simple bottom
  indicator (Freefall-style dot) shows "Executing: …" and what's
  queued next; finished commands disappear. The mic stays live while
  executing, so you can queue more or stop it. Stop synonyms work:
  stop, not anymore, enough, that's enough, no more, cancel… — not
  only exact "stop". A continuous task keeps executing while the
  indicator shows it; queued commands run after it stops.

- **Guide/show mode + live correction + takeover** (Android
  equivalents of Skydive/Freefall ideas, applied where they fit):
  "show me where…" / "guide me…" draws a circle + arrow + label over
  the target and explains — it never clicks, you tap yourself.
  Corrections queue live mid-task; touching the screen yourself
  pauses the agent (your input wins); stop synonyms stop instantly;
  say "cursor faster/slower" to adjust cursor speed. Planner replies
  stream line-by-line (Gemini + OpenAI-compatible providers): each
  action executes as soon as its JSON line completes, through the
  same safety gate, instead of waiting for the full reply. Sources:
  upstream Freefall (github.com/walidboulanouar/freefall) and
  Skydive's guide/overlay approach, re-implemented for Android.
- **Hands-free & accessibility:** Setup card with steady-pointer
  (tremor-friendly longer pauses, drift never cancels), spoken
  status option, high-contrast labels; reduced motion follows the
  phone's system setting. Custom shortcut phrases save a whole
  repeated workflow behind one short phrase. Privacy exclude list:
  named apps are never read or sent to any provider. Learned app
  maps from explore mode speed up later navigation. Cheap/free
  model options come from your own free keys (see Model page).

## What's new in 0.0.14 (fixed build)

- **Smaller launcher icon:** the drop now sits smaller inside the icon
  with clear light-blue margin on every route (adaptive, legacy,
  round; resources renamed so the launcher re-reads them). Before,
  the adaptive foreground filled most of the 108dp canvas, so the
  launcher's centre crop made the drop huge and clipped at the edges.
- **Fresh setup includes the Gemini key:** first launch lands on
  Setup, whose first step is the Gemini API key (paste, test, pick a
  model), then permissions. Start with anything missing routes to
  the exact step; after the key tests OK it continues to Setup.
  Starting without a key (local commands + listening) is an explicit
  button in Setup.
- **Listening probes + recovery:** Activity now logs each step
  (mic permission, overlay, accessibility, key saved/missing,
  on-device speech ready/loading, foreground-service type, mic route,
  first-3-seconds peak level vs speech bar). If Android/HyperOS
  mutes a mic route (digital silence), Androfall retries plainer mic
  routes by itself; the speech bar is lower; on-device speech is
  pre-warmed during setup and a command spoken while it loads is
  buffered and processed when ready instead of dropped.

## What's new in 0.0.14

- **App drawer fixed:** "go to the app drawer" is now an instant
  on-phone command (Home + swipe-up drawer gesture), with the phrase
  in the on-device speech grammar. Before, there was no drawer
  command at all, so a mishear could land on the Drive app. Drawer
  mishears ("app drive", "app droor", "go to the drive") open the
  drawer; Drive opens only on a clear "open Drive" / "open Google
  Drive".
- **Paired ears, honestly:** Muse's own speech recognition cannot be
  embedded in this app (there is no Muse speech API to plug in), so
  the accuracy brain is Gemini speech-to-text: on-device Vosk shows
  your live words beside the pointer instantly, and Gemini
  speech-to-text verifies/corrects every non-trivial command in
  parallel — with command-phrase and installed-app-name hints —
  inside a ~1.5 s budget before acting. Exact instant commands
  (home, back, app drawer, exact app names) still act immediately;
  fuzzy/misheard app names now wait for that verification instead of
  opening on a guess. Both transcripts are logged in Activity. With
  no key or offline, on-device recognition alone still works.

## What's new in 0.0.13

- **Smaller Home logo:** the drop logo inside the big Home circle
  now sits at ~58% of the circle diameter, centered with breathing
  room around it, instead of filling the whole circle. Rings and
  status text unchanged. Same package, signing key, and launcher icon;
  install over 0.0.12.
- **Minimal text:** Home is just the center button, one status line,
  Start / Stop the cursor, and the bottom nav. Other pages keep only
  the labels needed to use them.
- **Start goes to Setup:** tapping Start (or the center button) with
  setup incomplete now opens the Setup page instead of only showing
  a message.
- **Pointer is the logo:** the floating cursor companion is now the
  confirmed purple-to-light-blue drop itself — soft white glow,
  clear white border so it pops on any screen — instead of the old
  yellow/orange or navy disc look. Same orientation (tip top-left),
  size, movement, and words-beside-it behaviour as the 0.0.9 pointer.
- **Pointer + listening fixed:** the new package name meant a fresh
  install with permissions reset, and Start only showed a toast when
  setup was incomplete — the service never started, so there was no
  pointer and no listening. Start now opens Setup when incomplete;
  when complete it immediately shows the pointer and starts the mic,
  with Activity log lines proving pointer shown + mic on, and plain
  errors instead of silent nothing. Pointer is drawn before any
  foreground-service step that could fail.

- **Confirmed final logo:** Habibur Rahman's confirmed logo — a
  purple-to-light-blue gradient drop with a soft built-in white glow
  and a little white border + shadow so it pops from the light-blue
  gradient background — is now the launcher icon (adaptive + legacy
  and round mipmaps generated from the exact image), the in-app
  logo, and the Home circle. The app stays shaded purple / blue /
  light-blue like the logo. Same package and signing key as the
  crash-fix build below; install over it.

- **Launch-crash hardening:** 0.0.10 and 0.0.11 both died on launch
  on the creator's Redmi (black screen, instantly gone) while 0.0.9
  opened fine, and the 0.0.11 guards never showed — so the failure
  sits outside the guarded UI build (window/insets setup or the
  draw pass, both new in 0.0.10). 0.0.12 therefore: shows a minimal
  navy first frame synchronously, defers and guards all other
  launch work, guards every custom view's draw pass, removes
  `clipPath` from drawing (logo corners are baked into the bitmap),
  throttles redraws, drops the Application class (back to the
  working 0.0.9 manifest shape), loads no native/Vosk/model code at
  launch, and cleans stale classes out of the dex (old package
  classes were being packaged in). Install over 0.0.11; key and
  permissions survive.

## What's new in 0.0.11

- **Crash guard:** 0.0.10 crashed on launch on the creator's Redmi and
  left no log. 0.0.11 catches launch/UI failures, shows the error on
  screen instead of dying, isolates each page so one broken page
  cannot stop the app opening, and saves any crash to a file shown in
  Activity on next open.
- **New logo, exact image:** Habibur Rahman's blue/violet comet-arrow
  logo is now the launcher icon (adaptive + legacy mipmaps generated
  from the exact image), the in-app logo, and the Home circle.
- **Whole-app palette matches the logo:** deep navy background with
  purple, blue, and light-blue shades across pages, buttons, bottom
  nav, cursor, listening rings, and notification icon. No cyan-ring
  or orange leftovers.
- **Package renamed** to `com.iamkinghabib.androfall` (was
  `com.king.androfall`). Same signing key, but Android treats it as a
  **fresh install**: paste the Gemini key again and allow permissions
  again, then uninstall the old app.

## What's new in 0.0.10

- **Renamed Androfall** (Android + Freefall), named by Habibur Rahman, its
  creator — credited on top in About and here, with everyone we
  learned from credited with links below. New package
  `com.iamkinghabib.androfall`: fresh install beside old Freefall — paste the
  key and allow permissions again, then uninstall the old app.
- **Androfall's own identity:** Habibur's chosen logo — cyan sound
  rings spiralling into a centre dot on deep navy, instead of the
  upstream orange Drop —
  across the launcher icon, in-app logo, Shazam-style Home circle and
  the cursor companion. Upstream Freefall is still credited below.

- **Layout fixed on tall phones:** the header title was clipped
  ("Freefa") under the status bar and the Home card sat narrow and
  left-aligned with dead space on the right. The app now handles
  edge-to-edge window insets itself (status bar, camera cutout,
  gesture bar), the "Androfall" title always gets the full remaining
  width and can never clip, and every block on every page
  (Home/Setup/Model/Activity/About) uses the full content width.
  Pages fill the screen evenly (flexible spacing, footer pinned),
  with less stray text.
- **Shazam-style Home:** one big round canopy button in the centre
  with cyan sound rings inside and pulsing listening rings while it
  listens; tap the circle to start/stop. Minimal text, the status
  line under the circle, and only the Stop button at the bottom
  while running (no "Androfall is running" button). Bottom nav order:
  Setup, Activity, Home (middle), Model, Options (About/credits inside Options).
- **No more long "Looking at the screen…":** Gemini step timeouts are
  hard-capped (8 s connect / 25 s read, max 3 model attempts, ~40 s
  overall per step), the cursor shows live progress ("Asking Gemini…
  step N", then "Still working… tap cursor to stop"), endpointing is
  faster, and opening an app — exact or confident fuzzy match — is
  always an instant local launch, never a Gemini round-trip.
- **Listens inside games:** the mic watchdog now runs every 3 s (a
  stop/resume race after launching a game could leave the mic dead),
  a partial wake lock keeps HyperOS from freezing listening in the
  background, and the speaker-media speech bar no longer mutes a
  close voice (it previously demanded peak levels a normal voice
  cannot reach over game audio).
- **Phone mic + TWS, like recording apps:** the phone mic is always
  the primary capture, pinned to the built-in mic; Bluetooth SCO is
  never forced, so AirPods/TWS music stays hi-fi while the phone mic
  hears you. A BLE (LE Audio), wired, or USB headset mic is captured
  concurrently where Android allows it, and whichever mic hears a
  command first/clearest owns it. Honest limit: classic Bluetooth
  (SCO) headset mics are not opened, because opening one forces
  call-quality audio and kills hi-fi music — with classic TWS the
  phone mic hears you instead, which works because the music is in
  your ears. The log says which mic is live.
- **Music is never a command:** with earbuds/headphones the phone
  mic cannot hear the music, so no media threshold is raised at all.
  Through the speaker, echo cancellation + noise suppression plus a
  media-level speech bar reject lyrics/game audio while his close
  voice still cuts through.

## What's new in 0.0.9

- **Bad-key gate:** if Google refuses the API key (401/403 key-invalid),
  Gemini stops completely — no Live reconnects, no model-switch spam, no
  retries — and setup + the cursor say once, plainly: "Gemini key not
  valid — paste a correct key in setup". On-device local commands keep
  working, and Gemini resumes by itself when a correct key is saved.
- **Test key:** setup validates the key with one cheap ListModels call
  (button + automatically after pasting), green/red in plain words.
  Pasted whitespace/newlines are stripped, and a key that looks
  truncated warns instead of failing mysteriously.
- **Paired listening:** the bundled on-device model is now the larger
  Vosk en-us-0.22-lgraph with a grammar constrained to command phrases
  plus every installed app name, so "open <app>" can only hear a real
  app. Gemini speech-to-text then verifies/corrects every non-trivial
  command (on-device transcript + app names as hints) — in parallel,
  with a hard ~1.5 s budget: slow network acts on the on-device result
  instead of waiting. Instant commands (home/back/open exact app)
  never wait. Both transcripts are logged plainly.
- **Mishears open nothing:** "open fiscal" shows "No app called fiscal"
  briefly instead of burning Gemini steps; fuzzy/phonetic matching
  only opens an app when the match is confident.
- **Real multi-page app:** Home (big breathing Drop with listening
  rings, status, last command, start/stop), Setup (animated checklist),
  Model (key + test + picker), Activity (log), About — bottom nav with
  animated indicator, page transitions, staggered entrances and press
  feedback throughout, upstream Freefall palette and logo.
- **Checklist ticks:** battery/autostart state is re-checked every time
  setup resumes; where HyperOS gives no reliable read-back (Autostart),
  "I allowed it" ticks the step manually and is remembered.

## What's new in 0.0.8

Audited against the other open-source Android agents and adopted what
clearly helps, re-implemented for this codebase (ideas credited below):

- **Instant search router:** "Open YouTube and search …", "Search … on
  Google", "Search for …" open straight to results — no Gemini wait.
  Flashlight and volume are instant local commands too.
- **Set-of-mark screenshots:** when a screenshot is sent, numbered
  badges matching the element ids are painted on it, so the model
  picks the exact element instead of guessing coordinates.
- **Event-driven settle:** after each action Androfall waits until the
  screen actually stops changing instead of a fixed sleep — faster
  when still, patient while a new screen loads.
- **Key vault:** the Gemini API key is encrypted at rest with an
  Android Keystore AES-256-GCM key (older plaintext keys migrate
  automatically on first read).
- **Quick Settings tile** to start/stop Androfall from the shade, and a
  **hardware kill switch**: double-press Volume Down stops everything.
- **Wider safety gate:** spoken "yes" is now also required before
  Send / Submit / Uninstall taps, not only delete/pay/transfer.
- **HyperOS survival rows** in setup: battery "no restrictions" and
  Autostart, one tap each.

## Upstream ideas: adopted and skipped

Adopted from [walidboulanouar/freefall](https://github.com/walidboulanouar/freefall)
(MIT), adapted to Android: cursor companion that flies to the target,
live partial transcripts beside it, instant command grammar with no model
call (scroll / open app / type / again / stop), fast on-phone decision
layer (is this a command? is it risky?) with Gemini as planner, safety
gate before delete/pay/transfer, stop-anytime, and a no-key dry-run demo.

Deliberately skipped for Android: menu-bar app and hold-to-talk shortcut
(replaced by the always-listening cursor), mouse/keyboard takeover and
Esc-to-stop (replaced by accessibility taps, tap/long-press cursor, voice
"stop"), multi-provider model picker (Gemini-only for now, behind a
provider interface), continuous screen streaming (too heavy for slow 4G
and a free key — one small screenshot only when needed), and local
Whisper (no usable on-phone speech service on the target phones).
