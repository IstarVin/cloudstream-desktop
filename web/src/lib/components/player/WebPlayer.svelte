<script lang="ts">
  import {
    Captions,
    ChevronDown,
    Gauge,
    Layers,
    ListVideo,
    Lock,
    Maximize,
    Minimize,
    Monitor,
    MoveHorizontal,
    Pause,
    PictureInPicture2,
    Play,
    RectangleHorizontal,
    RefreshCw,
    RotateCcw,
    SkipBack,
    SkipForward,
    Square,
    Sun,
    Volume2,
    VolumeX,
    X,
    ZoomIn,
  } from "@lucide/svelte";
  import { useQueryClient } from "@tanstack/svelte-query";
  import { onDestroy, tick, untrack } from "svelte";
  import { fade } from "svelte/transition";
  import { formatTime } from "../../api";
  import { cast } from "../../cast.svelte";
  import { player } from "../../player.svelte";
  import { playerGestures } from "../../player/gestures";
  import { heldRepeat, keptByFocus, type Focus } from "../../player/keys";
  import { handsBackFocus } from "../../player/prompt-focus";
  import { loadLocal, prefs, saveLocal, type ResizeMode } from "../../player/prefs.svelte";
  import { scrubPosition, skipName } from "../../player/rules";
  import { cuesAt, delayCues } from "../../player/subtitle-lines";
  import { sources } from "../../sources.svelte";
  import { webPlayer } from "../../web-player.svelte";
  import PlayerLoading from "./PlayerLoading.svelte";
  import PlayerPanel, { type Panel } from "./PlayerPanel.svelte";
  import SeekBar from "./SeekBar.svelte";
  import SkipPrompt from "./SkipPrompt.svelte";
  import UpNextCard from "./UpNextCard.svelte";

  // iOS leaves the volume to the hardware buttons: setting it on a video does nothing.
  const volumeControl = (() => {
    const v = document.createElement("video");
    v.volume = 0.5;
    return v.volume === 0.5;
  })();
  /** iPhone Safari has no element fullscreen, only this one for the video itself. */
  type PhoneVideo = HTMLVideoElement & { webkitEnterFullscreen?: () => void };

  const p = webPlayer;
  const client = useQueryClient();

  // Watch progress shown on the title and home screens is only fetched on load, so refetch it once a save lands.
  p.onProgressSaved = () => {
    client.invalidateQueries({ queryKey: ["continue"] });
    client.invalidateQueries({ queryKey: ["history"] });
    client.invalidateQueries({ queryKey: ["details"] });
  };
  onDestroy(() => (p.onProgressSaved = null));
  const pref = $derived(prefs.value);

  let root = $state<HTMLDivElement | null>(null);
  let video = $state<HTMLVideoElement | null>(null);
  let panel = $state<Panel | null>(null);
  let controls = $state(true);
  /** How high the control bar is: subtitles and prompts stay above it. */
  let barHeight = $state(0);
  let fullscreen = $state(false);
  const canFullscreen = $derived(
    !!root?.requestFullscreen || !!(video as PhoneVideo | null)?.webkitEnterFullscreen,
  );
  let hideTimer: ReturnType<typeof setTimeout> | undefined;
  // How the controls are being used: by which pointer, and whether it is still down on them.
  let lastPointer = "mouse";
  const pressed = new Set<number>();
  let seekDrag = false;
  /** The controls were last used with a pointer, not Tab: a focused one doesn't mean that the keyboard is on it. */
  let pointing = false;

  // Gesture feedback, as on the phone.
  let holding = $state(false);
  let rateBeforeHold = 1;
  let scrubTarget = $state<number | null>(null);
  let scrubFrom = $state(0);
  let lastScrubSeek = 0;
  let tapSeek = $state<{ side: -1 | 1; seconds: number } | null>(null);
  let tapSeekTimer: ReturnType<typeof setTimeout> | undefined;
  let level = $state<{ kind: "volume" | "brightness"; value: number } | null>(null);
  let levelTimer: ReturnType<typeof setTimeout> | undefined;
  let brightness = $state(1);

  // Fit / fill / zoom: scaling the stage keeps libass's canvas lined up with the picture.
  let box = $state({ w: 0, h: 0 });
  let natural = $state({ w: 0, h: 0 });
  const resolution = $derived(natural.w && natural.h ? `${natural.w}×${natural.h}` : null);
  const selectedQuality = $derived(p.levels.find((l) => l.id === p.level)?.label ?? "Auto");
  // Text subtitles follow the visible picture, excluding letterboxing. Zoom and stretch fill the box.
  const picture = $derived.by(() => {
    const fit = natural.w && natural.h ? Math.min(box.w / natural.w, box.h / natural.h) : 0;
    const w = fit && pref.resizeMode === "fit" ? natural.w * fit : box.w;
    const h = fit && pref.resizeMode === "fit" ? natural.h * fit : box.h;
    return { w, h, x: (box.w - w) / 2, y: (box.h - h) / 2 };
  });
  // Normalize to a landscape frame so portrait videos also leave enough width for a subtitle line.
  const subtitleSize = $derived(
    Math.max(12, Math.min(46, Math.min(picture.h, (picture.w * 9) / 16) * 0.046)),
  );
  // Above the control bar while it shows, however low the window. The floating window has none.
  const subtitleBottom = $derived.by(() => {
    const above = Math.max(picture.y + picture.h * 0.06, controls ? barHeight + 8 : 0);
    return p.minimized ? Math.min(above, picture.y + picture.h * 0.35) : above;
  });
  const stageTransform = $derived.by(() => {
    const { w, h } = box;
    const { w: vw, h: vh } = natural;
    if (!w || !h || !vw || !vh || pref.resizeMode === "fit") return "none";
    const fit = Math.min(w / vw, h / vh);
    if (pref.resizeMode === "zoom") return `scale(${Math.max(w / vw, h / vh) / fit})`;
    return `scale(${w / (vw * fit)}, ${h / (vh * fit)})`;
  });
  const RESIZE = [
    { mode: "fit", label: "Fit", icon: RectangleHorizontal },
    { mode: "fill", label: "Stretch", icon: MoveHorizontal },
    { mode: "zoom", label: "Zoom", icon: ZoomIn },
  ] satisfies { mode: ResizeMode; label: string; icon: unknown }[];
  const resize = $derived(RESIZE.find((r) => r.mode === pref.resizeMode) ?? RESIZE[0]);

  const busy = $derived(p.status === "resolving" || p.status === "loading" || p.buffering);
  /** Nothing of this episode has been shown yet. */
  const loading = $derived(!p.pictured && (p.status === "resolving" || p.status === "loading"));
  /**
   * The loading screen has the middle and the timeline's place to itself: there is nothing to play yet. Not when a
   * stream waits for the viewer to press play, paused or refused by the browser.
   */
  const covered = $derived(loading && !p.minimized && !(p.status === "loading" && p.paused));
  /** What the screen says is under way; the loading screen says it itself. */
  const statusMessage = $derived(busy && !covered && p.status !== "error" ? p.message : null);

  // ---- making room for the prompts ----------------------------------------------------------------------------

  /** A window too low to stack the prompts over one another (the same height as in the styles). */
  const low = $derived(box.h < 480 || (box.h < 600 && box.w >= 568));
  let topHeight = $state(0);
  let middleHeight = $state(0);
  let promptsWidth = $state(0);
  let promptsHeight = $state(0);
  /** Previous and Next give way to the up next card, and in a low window to any card. */
  const playAlone = $derived(p.upNext != null || (low && p.noSound));
  /** In a low window a card stands beside the centre buttons, so they move over. */
  const aside = $derived(low && controls && (p.upNext != null || p.noSound));
  /**
   * Elsewhere they move up when the stack reaches their row, as far as the window has room. In a wide window the stack
   * stands beside them.
   */
  const lift = $derived.by(() => {
    if (low || !controls || !promptsHeight || box.w >= 940) return 0;
    /* Above and below the buttons, which stand at the player's centre. */
    const room = (box.h - middleHeight) / 2;
    return clamp(barHeight + promptsHeight + 12 - room, 0, Math.max(0, room - topHeight));
  });

  let shownPrompts = 0;
  /** Numbers the prompts as they come: in a low window the newest stands nearest the edge. */
  function arrived(node: HTMLElement) {
    node.style.setProperty("--arrived", String(-++shownPrompts));
  }

  // What is about to be put away hands its focus to the player.
  $effect.pre(() => {
    const gone = [
      covered && ".middle, .position",
      p.status === "error" && ".middle",
      // Switched off while links are looked for, which would drop the focus too.
      p.status === "resolving" && ".middle .play",
      playAlone && ".middle .mid",
      // The styles put it away there.
      low && p.upNext != null && ".no-sound",
    ]
      .filter(Boolean)
      .join();
    if (!gone) return;
    untrack(() => {
      if (document.activeElement?.closest(gone)) root?.focus({ preventScroll: true });
    });
  });
  /** The title, as asked for until its details are in. */
  const name = $derived(p.item?.details.name ?? p.request?.target.title ?? "");
  const subtitleLine = $derived(
    [p.label, p.current && `${p.current.source} ${p.current.qualityLabel}`, resolution]
      .filter(Boolean)
      .join(" · "),
  );

  let nameElement = $state<HTMLElement | null>(null);
  /** The name doesn't fit its room in the top row. */
  let cut = $state(false);
  /** The name that is shown whole, however many lines it takes. */
  let whole = $state("");
  const wholeName = $derived(!!name && whole === name);

  // A cut name opens on a press. While it is open nothing is cut to measure.
  $effect(() => {
    const element = nameElement;
    void name;
    if (!element || wholeName) return;
    // One line is cut at its end; where there are two, a whole line more is hidden below them.
    const measure = () =>
      (cut =
        element.scrollWidth > element.clientWidth ||
        element.scrollHeight > element.clientHeight + 16);
    const resize = new ResizeObserver(measure);
    resize.observe(element);
    // The app's own font can be wider than the one that stood in for it.
    void document.fonts.ready.then(measure);
    return () => resize.disconnect();
  });

  $effect(() => {
    const v = video;
    if (v) untrack(() => p.bind(v));
    return () => p.unbind();
  });

  /** Controls hide after a moment while playing; interactions outside gestures show them again. */
  function poke() {
    if (holding || p.scrubbing) return;
    controls = true;
    clearTimeout(hideTimer);
    hideTimer = setTimeout(
      () => {
        if (p.paused || panel || sources.open || p.status !== "playing") return;
        // In use: look again later.
        if (inUse()) poke();
        else hideControls();
      },
      lastPointer === "mouse" ? 1000 : 3000,
    );
  }
  const inUse = () =>
    pressed.size > 0 ||
    seekDrag ||
    // :hover sticks after a tap, so it only counts for the mouse. A prompt counts as well: it would move from under the
    // pointer as the controls went.
    (lastPointer === "mouse" &&
      !!root?.querySelector(
        ".chrome :is(button, input, .bottom):hover, .prompts :is(button, .card):hover",
      ));

  function pointerDown(e: PointerEvent) {
    lastPointer = e.pointerType;
    pointing = true;
  }
  /** A press on the controls ended, wherever the pointer is by now. */
  function pointerEnd(e: PointerEvent) {
    if (pressed.delete(e.pointerId)) poke();
  }
  function pointerMove(e: PointerEvent) {
    if (e.pointerType !== "mouse") return;
    lastPointer = e.pointerType;
    // Released where no pointerup could reach the page.
    if (!e.buttons) pressed.delete(e.pointerId);
    if (!holding) poke();
  }
  /** Hidden controls are inert, so focus moves to the player first; a control reached by keyboard stays on screen. */
  function hideControls() {
    const active = document.activeElement;
    if (active instanceof HTMLElement && active.closest(".chrome") && root?.contains(active)) {
      if (active.matches(":focus-visible") && !pointing) return;
      root.focus({ preventScroll: true });
    }
    controls = false;
  }
  $effect(() => {
    // Speed holds and swipe-seeks keep the picture clear, even while the video is paused.
    if (holding || p.scrubbing) {
      controls = false;
      clearTimeout(hideTimer);
      return;
    }
    // Under the sheet they stay too: its button has to be there to take focus back.
    if (p.paused || panel || sources.open || p.status !== "playing") {
      controls = true;
      clearTimeout(hideTimer);
    } else if (controls) poke();
  });

  // The sources sheet opens on its own when auto-play is off or every link failed.
  $effect(() => {
    if (p.pickSource) untrack(openSources);
  });

  function openSources() {
    const item = p.item;
    if (!item) return;
    const d = item.details;
    sources.show({
      provider: d.provider,
      url: d.url,
      data: item.data,
      title: d.name,
      label: p.label,
    });
  }

  function flash(kind: "volume" | "brightness", value: number) {
    level = { kind, value };
    clearTimeout(levelTimer);
    levelTimer = setTimeout(() => (level = null), 800);
  }

  function setVolume(v: number) {
    if (!video || !volumeControl) return;
    video.volume = Math.min(1, Math.max(0, v));
    if (video.volume > 0) video.muted = false;
    flash("volume", video.volume);
  }

  function tapSeekBy(side: -1 | 1) {
    const step = pref.seekStep;
    tapSeek = {
      side,
      seconds: (tapSeek?.side === side ? tapSeek.seconds : 0) + step,
    };
    p.seekBy(side * step);
    clearTimeout(tapSeekTimer);
    tapSeekTimer = setTimeout(() => (tapSeek = null), 700);
  }

  const gestures = playerGestures({
    tap(pointer) {
      if (panel) {
        panel = null;
        return;
      }
      if (pointer === "mouse") {
        p.toggle();
        poke();
      } else if (controls && !p.paused) {
        clearTimeout(hideTimer);
        hideControls();
      } else poke();
    },
    doubleCenter(pointer) {
      if (pointer === "mouse") void toggleFullscreen();
    },
    sideTap: tapSeekBy,
    holdStart() {
      if (!video) return;
      holding = true;
      controls = false;
      clearTimeout(hideTimer);
      rateBeforeHold = p.speedLock ?? video.playbackRate;
      video.playbackRate = pref.holdSpeed;
      if (video.paused) p.toggle();
    },
    holdSwipe(direction) {
      if (!holding || !video || (direction === "up") === (p.speedLock != null)) return;
      navigator.vibrate?.(10);
      if (direction === "up") p.lockRate(pref.holdSpeed, rateBeforeHold);
      else {
        p.unlockRate();
        // The finger is still down, so the speed is still held.
        video.playbackRate = pref.holdSpeed;
      }
    },
    holdEnd() {
      if (!holding) return;
      holding = false;
      if (video)
        video.playbackRate = p.speedLock == null ? rateBeforeHold : video.defaultPlaybackRate;
    },
    scrub(fraction, done) {
      if (p.duration > 0) {
        if (scrubTarget == null) {
          scrubFrom = p.position;
          p.beginScrub();
        }
        const target = scrubPosition(scrubFrom, fraction, p.duration, pref.swipeSeekSpan);
        scrubTarget = target;
        // Seek along the way now and then, so the picture follows the finger.
        const now = Date.now();
        if (done || now - lastScrubSeek > 200) {
          lastScrubSeek = now;
          p.seekTo(target);
        }
      }
      // Also when the video is gone, or the pill would still be there next time.
      if (done) {
        scrubTarget = null;
        p.endScrub();
      }
    },
    vertical(side, delta, done) {
      if (done) return;
      if (side === 1 && pref.volumeGesture && video) setVolume(video.volume + delta * 1.5);
      if (side === -1 && pref.brightnessGesture) {
        brightness = Math.min(1, Math.max(0.15, brightness + delta * 1.5));
        flash("brightness", brightness);
      }
    },
    options: () => ({
      swipeSeek: pref.swipeSeek,
      vertical: (volumeControl && pref.volumeGesture) || pref.brightnessGesture,
    }),
  });

  async function toggleFullscreen() {
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else if (root?.requestFullscreen) {
        await root.requestFullscreen({ navigationUI: "hide" });
        // Phones turn to landscape for the video; not every browser allows it.
        await (screen.orientation as { lock?: (o: string) => Promise<void> })
          .lock?.("landscape")
          .catch(() => {});
      } else (video as PhoneVideo | null)?.webkitEnterFullscreen?.();
    } catch {
      // Fullscreen refused (e.g. not from a user gesture).
    }
  }

  async function togglePip() {
    if (!video) return;
    try {
      if (document.pictureInPictureElement) await document.exitPictureInPicture();
      else await video.requestPictureInPicture();
    } catch {
      // Not supported here.
    }
  }

  function cycleResize() {
    const i = RESIZE.findIndex((r) => r.mode === pref.resizeMode);
    prefs.update({ resizeMode: RESIZE[(i + 1) % RESIZE.length].mode });
    poke();
  }

  function close() {
    if (document.fullscreenElement) void document.exitFullscreen().catch(() => {});
    panel = null;
    p.close();
  }

  /** Shrinks the player to a floating window that keeps playing while the app is used. */
  function minimize() {
    void setMinimized(true);
  }

  let morph: Animation | undefined;
  let morphing = $state(false);

  /** Glides the box from where it was ([first]) to where it is now ([last]). */
  function glide(el: HTMLElement, first: DOMRect, last: DOMRect, from: number, to: number) {
    if (matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const frame = (r: DOMRect, radius: number) => ({
      top: `${r.top}px`,
      left: `${r.left}px`,
      width: `${r.width}px`,
      height: `${r.height}px`,
      right: "auto",
      bottom: "auto",
      borderRadius: `${radius}px`,
    });
    morphing = true;
    const run = el.animate([frame(first, from), frame(last, to)], {
      duration: 300,
      easing: "cubic-bezier(0.32, 0.72, 0, 1)",
    });
    morph = run;
    const done = () => {
      if (morph === run) morphing = false;
    };
    run.finished.then(done, done);
  }

  /** Flips between the full screen and the floating window, gliding the box from one to the other. */
  async function setMinimized(next: boolean) {
    if (!root || p.minimized === next) return;
    if (document.fullscreenElement) await document.exitFullscreen().catch(() => {});
    const el = root;
    const first = el.getBoundingClientRect();
    morph?.cancel();
    panel = null;
    p.minimized = next;
    await tick();
    if (next) {
      // Lifted on a taller screen, the window would end up above the top edge of this one.
      fitDock();
      await tick();
    }
    glide(el, first, el.getBoundingClientRect(), next ? 0 : 12, next ? 12 : 0);
  }

  // ---- the floating window: drag it, and it settles against the nearest side edge ------------------------------

  const DOCK_KEY = "player-mini";
  const EDGE_GAP = 12;
  /** How near the top it may settle: below the navigation, which is up there in a wide window (--nav-top). */
  const topGap = () => (matchMedia("(min-width: 900px)").matches ? 68 : EDGE_GAP);
  const clamp = (v: number, lo: number, hi: number) => Math.min(Math.max(v, lo), Math.max(lo, hi));

  /** Which side edge the window sits on, and how far it has been lifted off the bottom. */
  let dock = $state<{ side: "left" | "right"; lift: number }>(
    loadLocal(DOCK_KEY, { side: "right", lift: 0 }),
  );
  let drag = $state<{ x: number; y: number } | null>(null);
  let grab: { px: number; py: number; rect: DOMRect; moved: boolean } | null = null;
  let swallowClick = false;

  function dragDown(e: PointerEvent) {
    if (e.button !== 0 || !root) return;
    morph?.cancel();
    morphing = false;
    grab = {
      px: e.clientX,
      py: e.clientY,
      rect: root.getBoundingClientRect(),
      moved: false,
    };
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
  }

  function dragMove(e: PointerEvent) {
    const g = grab;
    if (!g) return;
    const dx = e.clientX - g.px;
    const dy = e.clientY - g.py;
    if (!g.moved && Math.hypot(dx, dy) < 6) return;
    g.moved = true;
    // Stay on screen while dragging.
    drag = {
      x: clamp(dx, -g.rect.left, innerWidth - g.rect.right),
      y: clamp(dy, -g.rect.top, innerHeight - g.rect.bottom),
    };
  }

  async function dragUp() {
    const g = grab;
    grab = null;
    if (!g?.moved || !root) return;
    swallowClick = true;
    setTimeout(() => (swallowClick = false), 50);
    const el = root;
    const first = el.getBoundingClientRect();
    const side = first.left + first.width / 2 < innerWidth / 2 ? "left" : "right";
    // Settle on the nearer edge, keeping the height it was dropped at (between the tab bar and the top).
    drag = null;
    dock = { side, lift: 0 };
    await tick();
    const rest = el.getBoundingClientRect();
    const lift = clamp(rest.bottom - first.bottom, 0, rest.bottom - rest.height - topGap());
    dock = { side, lift };
    saveLocal(DOCK_KEY, dock);
    await tick();
    glide(el, first, el.getBoundingClientRect(), 12, 12);
  }

  /** A shorter screen can leave the window above the top edge; bring it back down. */
  function fitDock() {
    if (!p.minimized || !root) return;
    const over = topGap() - root.getBoundingClientRect().top;
    if (over > 0 && dock.lift > 0) dock = { ...dock, lift: Math.max(0, dock.lift - over) };
  }

  function expand() {
    if (swallowClick) return;
    fromMini = true;
    void setMinimized(false);
  }

  // ---- focus: into the player while it covers the page, back to what opened it afterwards ----------------------

  let shown: "closed" | "mini" | "full" = "closed";
  let fromMini = false;
  /** The last thing focused outside the player and any dialog. */
  let opener: HTMLElement | null = null;

  function noteFocus(e: FocusEvent) {
    const t = e.target;
    if (shown !== "full" && t instanceof HTMLElement && !t.closest("dialog") && !root?.contains(t))
      opener = t;
  }

  $effect(() => {
    const next = !p.open ? "closed" : p.minimized ? "mini" : "full";
    if (next === shown) return;
    const was = shown;
    shown = next;
    if (next === "full") controls = true;
    void tick().then(() => placeFocus(was, next));
  });

  function placeFocus(was: typeof shown, now: typeof shown) {
    if (now === "full") {
      const play = root?.querySelector<HTMLElement>(
        ".middle:not([inert]) .icon.play:not(:disabled)",
      );
      (play ?? root)?.focus({ preventScroll: true });
      return;
    }
    // Don't pull focus away from the page when the floating window goes on its own.
    if (was !== "full" && document.activeElement !== document.body) return;
    const usable = opener?.isConnected && opener.getClientRects().length;
    const back = usable && !(now === "mini" && fromMini) ? opener : null;
    fromMini = false;
    (
      back ??
      (now === "mini"
        ? root?.querySelector<HTMLElement>(".mini-hit")
        : document.getElementById("main-content"))
    )?.focus({ preventScroll: true });
  }

  /** Tab goes round the player's controls (or the open panel's) instead of leaving them. */
  async function cycleFocus(back: boolean) {
    pointing = false;
    if (!controls) {
      controls = true;
      await tick();
    }
    poke();
    const scope = root?.querySelector<HTMLElement>(".panel") ?? root;
    if (!scope) return;
    const items = [...scope.querySelectorAll<HTMLElement>("button, input, select, a[href]")].filter(
      (el) => !el.matches(":disabled") && !el.closest("[inert]") && el.getClientRects().length,
    );
    if (back) items.reverse();
    const from = document.activeElement;
    const side = back ? Node.DOCUMENT_POSITION_PRECEDING : Node.DOCUMENT_POSITION_FOLLOWING;
    const next =
      from && scope.contains(from)
        ? items.find((el) => el !== from && from.compareDocumentPosition(el) & side)
        : undefined;
    (next ?? items[0])?.focus();
  }

  function focusOf(el: HTMLElement | null): Focus {
    if (el?.closest(".panel")) return "panel";
    if (el?.closest(".seek")) return "seek";
    if (el?.matches(".volume")) return "volume";
    return el?.closest("input, select, textarea, [contenteditable]") ? "field" : "other";
  }

  function onKey(e: KeyboardEvent) {
    if (!p.open || p.minimized || sources.open || e.ctrlKey || e.metaKey || e.altKey) return;
    // A question on top (such as a device asking to sign in) handles its own keys.
    if (document.querySelector("dialog:modal")) return;
    if (e.key === "Tab") {
      // The "tap to start" button for a cast lies outside the player and has to stay reachable.
      if (cast.needsTap) return;
      e.preventDefault();
      void cycleFocus(e.shiftKey);
      return;
    }
    const t = e.target as HTMLElement | null;
    const focus = focusOf(t);
    if (keptByFocus(e.key, focus)) return poke();
    if (e.key === " " && t?.closest("button")) {
      // A button reached by keyboard takes Space itself. One that was clicked lets go of it, before the key comes up.
      if (!pointing) return;
      root?.focus({ preventScroll: true });
    }
    if (heldRepeat(e.key, e.repeat)) return e.preventDefault();
    const handled = () => {
      e.preventDefault();
      poke();
    };
    switch (e.key) {
      case " ":
      case "k":
        p.toggle();
        return handled();
      case "ArrowLeft":
        tapSeekBy(-1);
        return focus === "seek" ? handled() : e.preventDefault();
      case "ArrowRight":
        tapSeekBy(1);
        return focus === "seek" ? handled() : e.preventDefault();
      case "j":
        p.seekBy(-10);
        return handled();
      case "l":
        p.seekBy(10);
        return handled();
      case "ArrowUp":
        if (video) setVolume(video.volume + 0.05);
        return handled();
      case "ArrowDown":
        if (video) setVolume(video.volume - 0.05);
        return handled();
      case "m":
        if (video) video.muted = !video.muted;
        return handled();
      case "f":
        void toggleFullscreen();
        return handled();
      case "N":
        p.next();
        return handled();
      case "P":
        p.prev();
        return handled();
      case "s":
        p.skipNow();
        return handled();
      case "c":
        p.cycleSubtitle();
        return handled();
      case "Escape":
        if (panel) panel = null;
        else if (!document.fullscreenElement) minimize();
        return handled();
    }
    if (/^[0-9]$/.test(e.key) && p.duration > 0) {
      p.seekTo((Number(e.key) / 10) * p.duration);
      handled();
    }
  }

  // Leaving the tab can keep the video in a floating window (Chrome's automatic picture-in-picture).
  $effect(() => {
    if (!("mediaSession" in navigator)) return;
    try {
      navigator.mediaSession.setActionHandler(
        "enterpictureinpicture" as MediaSessionAction,
        pref.autoPip && p.open ? () => void video?.requestPictureInPicture() : null,
      );
    } catch {
      // Unsupported.
    }
  });

  // ---- subtitles: WebVTT drawn here, so size, box and position follow the settings ----------------------------

  let cues = $state<DocumentFragment[]>([]);
  let cueBox = $state<HTMLDivElement | null>(null);
  const draw = (due: TextTrackCue[]) => (cues = due.map((c) => (c as VTTCue).getCueAsHTML()));
  /** Counts the subtitle files the browser has read, whose cues are only there then. */
  let tracksRead = $state(0);
  $effect(() => {
    const v = video;
    const id = p.subtitle;
    const embedded = p.embeddedTrack;
    void p.loadedSubs.length;
    p.textTrack = null;
    if (!v) return;
    let active: TextTrack | null = embedded;
    for (const el of v.querySelectorAll("track")) {
      const on = el.dataset.id === id && !!el.dataset.vtt;
      el.track.mode = on ? "hidden" : "disabled";
      if (on) active = el.track;
    }
    cues = [];
    if (!active && p.embeddedSub >= 0) {
      // The browser draws the subtitles of an HLS stream itself.
      const all = v.textTracks;
      const find = () => (p.textTrack = [...all].find((t) => t.mode === "showing") ?? null);
      all.addEventListener("change", find);
      find();
      return () => all.removeEventListener("change", find);
    }
    p.textTrack = active;
    if (!active) return;
    const track = active;
    const update = () => draw([...(track.activeCues ?? [])]);
    track.addEventListener("cuechange", update);
    update();
    return () => track.removeEventListener("cuechange", update);
  });
  $effect(() => {
    const delay = p.subtitleDelay;
    void tracksRead;
    // A stream's own subtitles come in as it loads.
    if (delay) void p.position;
    const track = p.textTrack;
    // A hidden track is drawn here; the browser does the others.
    if (track && delayCues(track, delay) && video && track.mode === "hidden")
      draw(cuesAt(track, video.currentTime));
  });
  $effect(() => {
    if (!cueBox) return;
    cueBox.replaceChildren(
      ...cues.map((f) => {
        const line = document.createElement("span");
        line.className = "cue";
        line.append(f.cloneNode(true));
        return line;
      }),
    );
  });
</script>

<svelte:window
  onkeydown={onKey}
  onpagehide={() => p.saveOnExit()}
  onresize={fitDock}
  onpointerdowncapture={pointerDown}
  onpointerup={pointerEnd}
  onpointercancel={pointerEnd}
  onblur={() => pressed.clear()}
/>
<svelte:document
  onfocusin={noteFocus}
  onfullscreenchange={() => (fullscreen = !!document.fullscreenElement)}
/>

{#if p.open}
  <div
    class={[
      "player",
      {
        idle: !controls,
        mini: p.minimized,
        left: p.minimized && dock.side === "left",
        dragging: !!drag,
        morphing,
        "above-bar": player.active,
      },
    ]}
    bind:this={root}
    role="region"
    aria-label="Video player"
    tabindex="-1"
    onpointermove={pointerMove}
    bind:clientWidth={box.w}
    bind:clientHeight={box.h}
    style:--sub-scale={pref.subtitleScale}
    style:--sub-size="{subtitleSize}px"
    style:--lift="{dock.lift}px"
    style:transform={drag ? `translate(${drag.x}px, ${drag.y}px)` : null}
  >
    <div
      class="stage"
      style:transform={stageTransform}
      style:filter={brightness < 1 ? `brightness(${brightness})` : null}
    >
      <!-- svelte-ignore a11y_media_has_caption -->
      <video
        bind:this={video}
        playsinline
        preload="auto"
        onemptied={() => (natural = { w: 0, h: 0 })}
        onloadedmetadata={(e) =>
          (natural = {
            w: e.currentTarget.videoWidth,
            h: e.currentTarget.videoHeight,
          })}
        onresize={(e) =>
          (natural = {
            w: e.currentTarget.videoWidth,
            h: e.currentTarget.videoHeight,
          })}
        onplaying={() => p.onVideoEvent("playing")}
        onloadeddata={() => p.onVideoEvent("loadeddata")}
        oncanplay={() => p.onVideoEvent("canplay")}
        onwaiting={() => p.onVideoEvent("waiting")}
        onpause={() => p.onVideoEvent("pause")}
        onplay={() => p.onVideoEvent("play")}
        onseeking={() => p.onVideoEvent("seeking")}
        onended={() => p.onVideoEvent("ended")}
        onratechange={() => p.onVideoEvent("ratechange")}
        onvolumechange={() => p.onVideoEvent("volumechange")}
      >
        {#each p.loadedSubs as s (s.id)}
          {#if s.src}
            <track
              kind="subtitles"
              src={s.src}
              label={s.lang}
              data-id={s.id}
              data-vtt="1"
              onload={() => tracksRead++}
            />
          {/if}
        {/each}
      </video>
    </div>

    <div
      class={["subs", { boxed: pref.subtitleBackground }]}
      bind:this={cueBox}
      style:left="{picture.x + picture.w * 0.06}px"
      style:right="{picture.x + picture.w * 0.06}px"
      style:bottom="{subtitleBottom}px"
      aria-live="off"
    ></div>

    {#if !p.minimized}<div class="touch" {@attach gestures}></div>{/if}

    {#if loading && !p.minimized}
      <PlayerLoading
        details={p.item?.details ?? null}
        {name}
        episode={p.item ? p.label : (p.request?.target.label ?? null)}
        message={p.message}
        quiet={p.paused && p.status !== "resolving"}
      />
    {:else if busy && p.status !== "error" && (p.minimized || !controls)}
      <!-- With the controls, the play button and the title block say this. -->
      <div class="center-status" aria-hidden="true">
        <div class="spinner big"></div>
        {#if p.message}<span>{p.message}</span>{/if}
      </div>
    {/if}
    <!-- Said from one place, so that showing and hiding the controls doesn't repeat it. -->
    <div class="sr-only" role="status">{statusMessage}</div>

    {#if p.minimized}
      <button
        class="mini-hit"
        onclick={expand}
        onpointerdown={dragDown}
        onpointermove={dragMove}
        onpointerup={dragUp}
        onpointercancel={dragUp}
        aria-label="Expand player"
      ></button>
      <button class="mini-close" onclick={close} aria-label="Close player"
        ><X size={18} strokeWidth={2} aria-hidden="true" /></button
      >
      <div class="mini-bar">
        <div class="mini-text">
          <div class="title">{name}</div>
          <div class="sub">
            {p.status === "error" ? (p.message ?? "Couldn't play") : p.label}
          </div>
        </div>
        <button
          class="icon"
          onclick={() => p.toggle()}
          disabled={p.status === "resolving" || p.status === "error"}
          aria-label={p.status === "ended" ? "Replay" : p.paused ? "Play" : "Pause"}
        >
          {#if p.status === "ended"}<RotateCcw size={20} strokeWidth={2} aria-hidden="true" />
          {:else if p.paused}<Play
              size={20}
              fill="currentColor"
              strokeWidth={1.8}
              aria-hidden="true"
            />{:else}<Pause
              size={20}
              fill="currentColor"
              strokeWidth={1.8}
              aria-hidden="true"
            />{/if}
        </button>
      </div>
      <div class="mini-line">
        <div style:width="{p.duration > 0 ? (p.position / p.duration) * 100 : 0}%"></div>
      </div>
    {:else}
      {#if p.status === "error"}
        <div class="card error" role="alert" {@attach handsBackFocus}>
          <p>{p.message ?? "Couldn't play this episode"}</p>
          <div class="row">
            <!-- Without the title's details there is nothing to list sources for. -->
            {#if p.item}
              <button class="btn" onclick={openSources}
                ><Layers size={18} strokeWidth={1.8} aria-hidden="true" /> Sources</button
              >
            {/if}
            <button class="btn" onclick={() => p.retry()}
              ><RefreshCw size={18} strokeWidth={1.8} aria-hidden="true" /> Retry</button
            >
          </div>
        </div>
      {/if}

      {#if holding || (p.speedLock != null && !p.minimized)}
        <!-- As on Android: under the controls' top row while they show, at the top of the picture otherwise. -->
        <div
          class={["held-speed", "lit-edge", { under: controls }]}
          role="status"
          out:fade={{ duration: 180 }}
        >
          <span class="words">{p.speedLock != null ? p.rate : pref.holdSpeed}×</span>
          {#if p.speedLock != null}
            <Lock size={16} strokeWidth={1.8} aria-label="locked" />
            <!-- Says that the press was taken, and what it can do now. -->
            {#if holding}<span class="words hint">Swipe down to unlock</span>{/if}
          {:else}
            <span class="arrows" aria-hidden="true">
              {#each [0, 1, 2] as turn (turn)}
                <span style:animation-delay="{turn * 250 - 750}ms">
                  <Play size={14} strokeWidth={1.8} fill="currentColor" />
                </span>
              {/each}
            </span>
          {/if}
        </div>
      {/if}
      {#if scrubTarget != null}
        <div class="pill mid">
          {formatTime(scrubTarget)}
          <small
            >{scrubTarget >= scrubFrom ? "+" : "−"}{formatTime(
              Math.abs(scrubTarget - scrubFrom),
            )}</small
          >
        </div>
      {/if}
      {#if tapSeek}
        <div class={["tap-seek", tapSeek.side < 0 ? "left" : "right"]}>
          {tapSeek.side < 0 ? "−" : "+"}{tapSeek.seconds}s
        </div>
      {/if}
      {#if level}
        <!-- As on Android: upright at a side, the side away from the finger that swipes. -->
        <div class={["level", "lit-edge", level.kind === "volume" ? "at-left" : "at-right"]}>
          <span class="meter"><span style:height="{level.value * 100}%"></span></span>
          {#if level.kind === "volume"}<Volume2
              size={20}
              strokeWidth={1.8}
              aria-hidden="true"
            />{:else}<Sun size={20} strokeWidth={1.8} aria-hidden="true" />{/if}
        </div>
      {/if}

      <!-- A press on one holds the controls, or they could go and take the button from under the finger. -->
      <!-- svelte-ignore a11y_no_static_element_interactions -->
      <div
        class="prompts"
        style:bottom={controls ? `${barHeight + (low ? 8 : 12)}px` : "calc(24px + var(--safe-b))"}
        onpointerdown={(e) => controls && pressed.add(e.pointerId)}
        bind:clientWidth={promptsWidth}
        bind:clientHeight={promptsHeight}
      >
        <div class="start">
          {#if p.skip}
            {#key p.skip}
              <div class="slot" {@attach arrived}>
                <SkipPrompt name={skipName(p.skip)} {controls} onskip={() => p.skipNow()} />
              </div>
            {/key}
          {/if}
          {#if p.noSound}
            <div class="card no-sound" role="status" {@attach handsBackFocus} {@attach arrived}>
              <b>No sound from this source</b>
              <small
                >This browser can't play its audio format, probably Dolby or DTS. Try another
                source, or play it on the desktop player.</small
              >
              <div class="row">
                <button class="btn primary" onclick={openSources}>Sources</button>
                <button class="btn" onclick={() => p.dismissNoSound()}>Dismiss</button>
              </div>
            </div>
          {/if}
        </div>
        {#if p.upNext != null}
          <UpNextCard
            seconds={p.upNext}
            episode={p.item?.episodes[(p.item?.index ?? 0) + 1]}
            onplay={() => p.next()}
            oncancel={() => p.cancelUpNext()}
            {arrived}
          />
        {/if}
      </div>

      <!-- svelte-ignore a11y_no_static_element_interactions -->
      <div
        class={["chrome", { shown: controls, holding }]}
        inert={!controls}
        onpointerdown={(e) => pressed.add(e.pointerId)}
      >
        <div class="top" bind:clientHeight={topHeight}>
          <button class="icon" onclick={minimize} aria-label="Minimize player" title="Minimize"
            ><ChevronDown size={26} strokeWidth={1.8} aria-hidden="true" /></button
          >
          <!-- Put away while loading: the loading screen names the title itself. -->
          <div class={["titles", { covered }]} inert={covered}>
            <div class={["title", { whole: wholeName }]} bind:this={nameElement}>{name}</div>
            {#if statusMessage}
              <div class="sub" aria-hidden="true">{statusMessage}</div>
            {:else if subtitleLine}
              <div class="sub">{subtitleLine}</div>
            {/if}
            {#if p.media.length}
              <div class="sub media">{p.media.join(" · ")}</div>
            {/if}
            {#if cut || wholeName}
              <button
                class="expand"
                aria-label={wholeName ? "Shorten the title" : "Show the whole title"}
                aria-expanded={wholeName}
                onclick={() => (whole = wholeName ? "" : name)}
              ></button>
            {/if}
          </div>
          <button
            class="action size"
            onclick={cycleResize}
            aria-label={`Video size: ${resize.label}. Change`}
            title="Video size"
            ><resize.icon size={19} strokeWidth={1.8} aria-hidden="true" /><span
              >{resize.label}</span
            ></button
          >
          {#if "pictureInPictureEnabled" in document && document.pictureInPictureEnabled}
            <button class="icon" onclick={togglePip} aria-label="Picture in picture"
              ><PictureInPicture2 size={20} strokeWidth={1.8} aria-hidden="true" /></button
            >
          {/if}
        </div>

        <!-- An error's card stands in their place, with its own way on. -->
        <div
          class={["middle", { covered: covered || p.status === "error" }]}
          inert={covered || p.status === "error"}
          bind:clientHeight={middleHeight}
          style:right={aside ? `${promptsWidth + 16}px` : null}
          style:--raise="{lift}px"
        >
          <button
            class={["icon mid", { covered: playAlone }]}
            inert={playAlone}
            onclick={() => p.prev()}
            disabled={!p.hasPrev}
            aria-label="Previous episode"
            ><SkipBack size={26} fill="currentColor" strokeWidth={1.8} aria-hidden="true" /></button
          >
          <button
            class="icon play"
            onclick={() => p.toggle()}
            disabled={p.status === "resolving" || p.status === "error"}
            aria-label={p.status === "ended" ? "Replay" : p.paused ? "Play" : "Pause"}
          >
            {#if busy && !covered && p.status !== "error"}
              <span class="spinner ring" aria-hidden="true"></span>
            {/if}
            {#if p.status === "ended"}<RotateCcw
                size={32}
                strokeWidth={2}
                aria-hidden="true"
              />{:else if p.paused}<Play
                size={34}
                fill="currentColor"
                strokeWidth={1.8}
                aria-hidden="true"
              />{:else}<Pause
                size={34}
                fill="currentColor"
                strokeWidth={1.8}
                aria-hidden="true"
              />{/if}
          </button>
          <button
            class={["icon mid", { covered: playAlone }]}
            inert={playAlone}
            onclick={() => p.next()}
            disabled={!p.hasNext}
            aria-label="Next episode"
            ><SkipForward
              size={26}
              fill="currentColor"
              strokeWidth={1.8}
              aria-hidden="true"
            /></button
          >
        </div>

        <div class="bottom" bind:clientHeight={barHeight}>
          <!-- Put away while loading, but keeping its room so that nothing jumps. -->
          <div class={["position", { covered }]} inert={covered}>
            <div class="time">
              <span>{formatTime(p.position)}</span>
              {#if p.duration > 0}
                <button
                  type="button"
                  class="time-toggle"
                  onclick={() => prefs.update({ showTotalDuration: !pref.showTotalDuration })}
                  aria-label={pref.showTotalDuration
                    ? "Show time remaining"
                    : "Show total duration"}
                  title={pref.showTotalDuration ? "Show time remaining" : "Show total duration"}
                >
                  {pref.showTotalDuration
                    ? formatTime(p.duration)
                    : `−${formatTime(Math.max(0, p.duration - p.position))}`}
                </button>
              {/if}
            </div>
            <SeekBar
              position={p.position}
              duration={p.duration}
              buffered={p.buffered}
              skips={p.skips}
              onseek={(t) => p.seekTo(t)}
              onscrub={(t) => {
                seekDrag = t != null;
                poke();
              }}
            />
          </div>
          <div class="actions">
            <button class="icon" onclick={close} aria-label="Stop and close player" title="Stop"
              ><Square size={20} fill="currentColor" strokeWidth={1.8} aria-hidden="true" /></button
            >
            <button
              class="icon"
              onclick={() => video && (video.muted = !video.muted)}
              aria-label={pref.muted ? "Unmute" : "Mute"}
              >{#if pref.muted || pref.volume === 0}<VolumeX
                  size={20}
                  strokeWidth={1.8}
                  aria-hidden="true"
                />{:else}<Volume2 size={20} strokeWidth={1.8} aria-hidden="true" />{/if}</button
            >
            {#if volumeControl}
              <div class="volume-bar">
                <div class="track">
                  <div style:width="{(pref.muted ? 0 : pref.volume) * 100}%"></div>
                </div>
                <input
                  class="volume"
                  type="range"
                  min="0"
                  max="1"
                  step="0.01"
                  value={pref.muted ? 0 : pref.volume}
                  aria-label="Volume"
                  aria-valuetext="{Math.round((pref.muted ? 0 : pref.volume) * 100)}%"
                  oninput={(e) => setVolume(Number(e.currentTarget.value))}
                />
              </div>
            {/if}
            <span class="spacer"></span>
            <button
              class="action"
              onclick={() => (panel = panel === "speed" ? null : "speed")}
              aria-label={p.rate === 1 ? "Speed" : `Speed: ${p.rate}×`}
              aria-expanded={panel === "speed"}
              title="Speed"
              ><Gauge size={19} strokeWidth={1.8} aria-hidden="true" /><span
                >{p.rate === 1 ? "Speed" : `${p.rate}×`}</span
              ></button
            >
            <button class="action" onclick={openSources} aria-label="Sources" title="Sources"
              ><Layers size={19} strokeWidth={1.8} aria-hidden="true" /><span>Sources</span></button
            >
            <button
              class="action"
              onclick={() => (panel = panel === "tracks" ? null : "tracks")}
              aria-label="Audio & subs"
              aria-expanded={panel === "tracks"}
              title="Audio & subs"
              ><Captions size={19} strokeWidth={1.8} aria-hidden="true" /><span
                >Audio &amp; subs</span
              ></button
            >
            {#if p.levels.length > 1}
              <button
                class="action"
                onclick={() => (panel = panel === "quality" ? null : "quality")}
                aria-label={`Video quality: ${selectedQuality}${resolution ? `. Playing at ${resolution}` : ""}`}
                aria-expanded={panel === "quality"}
                title={`Video quality: ${selectedQuality}${resolution ? ` · ${resolution}` : ""}`}
                ><Monitor size={19} strokeWidth={1.8} aria-hidden="true" /><span
                  >{p.level < 0 ? "Quality" : selectedQuality}</span
                ></button
              >
            {/if}
            {#if (p.item?.episodes.length ?? 0) > 1}
              <button
                class="action"
                onclick={() => (panel = panel === "episodes" ? null : "episodes")}
                aria-label="Episodes"
                aria-expanded={panel === "episodes"}
                title="Episodes"
                ><ListVideo size={19} strokeWidth={1.8} aria-hidden="true" /><span>Episodes</span
                ></button
              >
            {/if}
            {#if canFullscreen}
              <button
                class="icon fullscreen"
                onclick={toggleFullscreen}
                aria-label={fullscreen ? "Exit fullscreen" : "Fullscreen"}
                >{#if fullscreen}<Minimize
                    size={20}
                    strokeWidth={1.8}
                    aria-hidden="true"
                  />{:else}<Maximize size={20} strokeWidth={1.8} aria-hidden="true" />{/if}</button
              >
            {/if}
          </div>
        </div>
      </div>

      {#if panel}
        <PlayerPanel {panel} onopen={(next) => (panel = next)} onclose={() => (panel = null)} />
      {/if}
    {/if}
  </div>
{/if}

<style>
  .player {
    position: fixed;
    inset: 0;
    z-index: 70;
    background: #000;
    color: #fff;
    overflow: hidden;
    container-type: size;
    user-select: none;
    -webkit-user-select: none;
  }
  .player.idle {
    cursor: none;
  }
  /* The player itself holds focus while its controls are hidden; a ring around the whole screen says nothing. */
  .player:focus {
    outline: none;
  }
  .stage {
    position: absolute;
    inset: 0;
    transform-origin: center;
    transition: transform 200ms ease;
  }
  /* The box is changing size every frame; the picture must keep up, not trail behind. */
  .player.morphing .stage {
    transition: none;
  }
  video {
    width: 100%;
    height: 100%;
    object-fit: contain;
    display: block;
  }
  .stage :global(canvas.JASSUB) {
    pointer-events: none;
  }
  .touch {
    position: absolute;
    inset: 0;
    touch-action: none;
  }

  .subs {
    position: absolute;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 2px;
    pointer-events: none;
    text-align: center;
    font-size: calc(var(--sub-scale) * var(--sub-size));
    line-height: 1.25;
    font-weight: 600;
    transition: bottom 200ms ease;
    white-space: pre-line;
  }
  .subs :global(.cue) {
    padding: 0 0.2em;
    text-shadow:
      0 0 3px #000,
      0 0 3px #000,
      0 1px 2px #000,
      0 0 6px #000;
  }
  .subs.boxed :global(.cue) {
    background: rgb(0 0 0 / 0.72);
    text-shadow: none;
    border-radius: var(--radius-xs);
    padding: 0.05em 0.35em;
  }
  /* Subtitles inside the stream (HLS/DASH renditions) use the browser's own renderer. */
  video::cue {
    font-size: calc(var(--sub-scale) * var(--sub-size));
  }

  .chrome {
    position: absolute;
    inset: 0;
    display: flex;
    flex-direction: column;
    justify-content: space-between;
    pointer-events: none;
    opacity: 0;
    transition: opacity 220ms ease;
    /* Scrims behind the two bars only; a low window keeps most of its picture clear. */
    background:
      linear-gradient(rgb(0 0 0 / 0.7), transparent) top / 100% min(160px, 35%) no-repeat,
      linear-gradient(transparent, rgb(0 0 0 / 0.8)) bottom / 100% min(260px, 55%) no-repeat;
  }
  .chrome.shown {
    opacity: 1;
  }
  .chrome.holding {
    transition: none;
  }
  .chrome.shown > * {
    pointer-events: auto;
  }
  .top {
    display: flex;
    align-items: flex-start;
    gap: 4px;
    padding: max(10px, env(safe-area-inset-top)) 12px 10px;
  }
  /* The picture's size and the rest of the top row stand at the right. */
  .size {
    margin-left: auto;
  }
  /* The icons at the ends line up with the title and the time, so their targets reach out past those edges. */
  .chrome .top > :first-child {
    margin-left: -5px;
  }
  .chrome .top > :last-child {
    margin-right: -8px;
  }
  .title {
    font-weight: 700;
    font-size: var(--fs-body-lg);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .sub {
    font-size: var(--fs-body-sm);
    color: rgb(255 255 255 / 0.75);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  /* At the player's own centre, not between the bars: a whole title must not move them. */
  .middle {
    position: absolute;
    top: 50%;
    left: 0;
    right: 0;
    translate: 0 calc(-50% - var(--raise, 0px));
    display: flex;
    justify-content: center;
    align-items: center;
    gap: clamp(20px, 8vw, 64px);
  }
  /* Taps and swipes between the buttons are for the picture. */
  .chrome.shown > .middle {
    pointer-events: none;
  }
  .middle > * {
    pointer-events: auto;
  }
  .bottom {
    padding: 0 16px max(12px, var(--safe-b));
  }
  /* They come back once the loading screen has faded out from under them. */
  .middle,
  .titles,
  .position {
    transition: opacity 150ms ease 250ms;
  }
  .middle {
    transition:
      opacity 150ms ease 250ms,
      translate 200ms ease,
      right 200ms ease;
  }
  .chrome .covered {
    visibility: hidden;
    opacity: 0;
    transition: none;
  }
  /* The title takes what the buttons leave, and is the one to be cut short. */
  .titles {
    position: relative;
    display: flex;
    flex-direction: column;
    justify-content: center;
    flex: 1;
    min-width: 0;
    /* As high as a button, so that one line of each stays level with them; a whole name grows downwards. */
    min-height: 44px;
    margin-inline: 4px 8px;
  }
  .titles .title {
    font-size: var(--fs-title);
    line-height: 22px;
  }
  .titles .sub {
    font-size: var(--fs-body);
    line-height: 20px;
  }
  .titles .sub.media {
    font-size: var(--fs-body-sm);
  }
  .titles .title.whole {
    white-space: normal;
    overflow-wrap: anywhere;
  }
  /* Over the title and its line: the two together are tall enough to hit. */
  .expand {
    position: absolute;
    inset: 0;
    border-radius: var(--radius-sm);
  }
  /* Down into the empty top of the timeline's touch area, to sit by its line. The timeline stays on top there. */
  .time {
    display: flex;
    justify-content: space-between;
    margin-bottom: -6px;
    font-size: var(--fs-body);
    line-height: 20px;
    font-variant-numeric: tabular-nums;
    color: rgb(255 255 255 / 0.85);
  }
  .time-toggle {
    position: relative;
  }
  .time-toggle {
    color: inherit;
    font: inherit;
    font-variant-numeric: inherit;
  }
  /* Pressing anywhere on the time does it: a taller target upwards only, the seek bar being below. */
  .time-toggle::after {
    content: "";
    position: absolute;
    inset: -24px 0 0 -8px;
  }
  .time-toggle:hover {
    color: #fff;
  }
  .actions {
    display: flex;
    align-items: center;
    gap: 2px;
    flex-wrap: wrap;
    /* As in the top row: 12px is what a button has around its icon. */
    margin-inline: -12px;
  }
  .spacer {
    flex: 1;
  }
  .fullscreen {
    margin-left: auto;
  }
  .icon {
    width: 44px;
    height: 44px;
    flex-shrink: 0;
    display: grid;
    place-items: center;
    border-radius: 50%;
    color: #fff;
    transition:
      background-color 150ms ease,
      transform 150ms ease;
  }
  .icon:hover:not(:disabled) {
    background: rgb(255 255 255 / 0.14);
  }
  .icon:active:not(:disabled) {
    transform: scale(0.92);
  }
  .icon:disabled {
    opacity: 0.35;
    cursor: default;
  }
  .icon.mid {
    width: 56px;
    height: 56px;
  }
  .icon.play {
    position: relative;
    width: 76px;
    height: 76px;
  }
  /* Busy: a ring around the icon, at full strength when the button itself is off. */
  .spinner.ring {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    border-width: 3px;
  }
  .icon.play:disabled {
    opacity: 1;
  }
  .icon.play:disabled :global(svg) {
    opacity: 0.35;
  }
  .icon.play :global(svg) {
    width: 34px;
    height: 34px;
  }
  /* Bare icons in the middle of the picture need a shadow to show over a bright one. */
  .middle :global(svg) {
    filter: drop-shadow(0 1px 6px rgb(0 0 0 / 0.6));
  }
  .action {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 44px;
    padding: 0 12px;
    border-radius: var(--radius-full);
    color: #fff;
    font-size: var(--fs-body);
    font-weight: 600;
    transition: background-color 150ms ease;
  }
  .action:hover {
    background: rgb(255 255 255 / 0.14);
  }
  /* The bottom row is icons alone, round like the buttons beside them. */
  .actions .action {
    justify-content: center;
    width: 44px;
    padding: 0;
  }
  .actions .action span {
    display: none;
  }
  /* The timeline's smaller sibling: a bare bar that thickens under the pointer, in a touch area as high as a button. */
  .volume-bar {
    position: relative;
    display: flex;
    align-items: center;
    width: 90px;
    height: 44px;
  }
  .volume-bar .track {
    width: 100%;
    height: 4px;
    border-radius: var(--radius-full);
    overflow: hidden;
    background: rgb(255 255 255 / 0.3);
    transition: height 140ms ease;
  }
  .volume-bar .track > div {
    height: 100%;
    border-radius: inherit;
    background: var(--accent);
  }
  .volume-bar:has(input:active) .track,
  .volume-bar:has(input:focus-visible) .track {
    height: 8px;
  }
  @media (hover: hover) {
    .volume-bar:hover .track {
      height: 8px;
    }
  }
  .volume-bar:has(input:focus-visible) .track {
    outline: 2px solid #fff;
    outline-offset: 3px;
  }
  .volume {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    margin: 0;
    padding: 0;
    border: 0;
    opacity: 0;
    cursor: pointer;
    appearance: none;
    background: transparent;
  }
  /* A thumb of no width, so that the pointer maps to the bar's very ends. */
  .volume::-webkit-slider-thumb {
    appearance: none;
    width: 0;
    height: 0;
  }
  .volume::-moz-range-thumb {
    width: 0;
    height: 0;
    border: 0;
  }

  .center-status {
    position: absolute;
    inset: 0;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 14px;
    pointer-events: none;
    font-size: var(--fs-body);
    color: rgb(255 255 255 / 0.85);
    text-align: center;
    padding: 16px;
  }
  .spinner.big {
    width: 44px;
    height: 44px;
    border-width: 3px;
  }
  /* One frame for what is asked over the picture, the up next card included. */
  .player :global(.card) {
    background: rgb(25 25 25 / 0.89);
    border: 1px solid var(--line);
    border-radius: var(--radius-lg);
    padding: 12px;
  }
  .player :global(.card .row) {
    display: flex;
    gap: 8px;
    margin-top: 12px;
  }
  .player :global(.card .row .btn) {
    position: relative;
    flex: 1;
    min-height: 40px;
    border-radius: var(--radius);
  }
  /* A 48px target around the 40px button. */
  .player :global(.card .row .btn::after) {
    content: "";
    position: absolute;
    inset: -5px 0;
  }
  .card.error {
    position: absolute;
    z-index: 3;
    top: 50%;
    left: 50%;
    transform: translate(-50%, -50%);
    width: min(380px, calc(100% - 32px));
    text-align: center;
  }
  .card.error p {
    margin: 0;
  }
  /* Skip and the no sound card at the left, up next at the right; what would touch goes a line higher. */
  .prompts {
    position: absolute;
    left: 16px;
    right: 16px;
    z-index: 3;
    display: flex;
    flex-direction: row-reverse;
    flex-wrap: wrap-reverse;
    align-items: flex-start;
    gap: 8px;
    pointer-events: none;
    transition: bottom 200ms ease;
  }
  .start {
    order: 1;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 8px;
    max-width: 100%;
    margin-right: auto;
  }
  .prompts :global(:is(button, .card)) {
    pointer-events: auto;
  }
  .no-sound {
    width: 292px;
    max-width: 100%;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .no-sound small {
    color: var(--muted);
  }
  /* In a stack with the up next card there is only room for what it is about and what to do. */
  @container (max-width: 599px) {
    .prompts:has(:global(.up-next)) .no-sound small {
      display: none;
    }
  }
  .slot:empty {
    display: none;
  }
  /* A low window has no height for a stack: side by side at the end edge, the newest nearest it. */
  @container (max-height: 479px) or ((max-height: 599px) and (min-width: 568px)) {
    .prompts {
      left: auto;
      /* Room is left for the play button. */
      max-width: calc(100% - 112px);
      flex-wrap: nowrap;
      align-items: flex-end;
    }
    .start {
      display: contents;
    }
    .slot,
    .prompts :global(.card) {
      order: var(--arrived);
    }
    .player .prompts :global(.card) {
      flex: 0 1 260px;
      min-width: 0;
      padding: 8px;
    }
    .player .prompts :global(.card .row) {
      margin-top: 8px;
    }
    .player .prompts :global(.card .row .btn) {
      padding-inline: 8px;
    }
    .no-sound small {
      display: none;
    }
    /* The episode it was about is over. */
    .prompts:has(:global(.up-next)) .no-sound {
      display: none;
    }
  }
  .btn.primary {
    background: var(--accent);
    color: var(--accent-ink);
  }

  .pill {
    position: absolute;
    left: 50%;
    transform: translateX(-50%);
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 8px 14px;
    border-radius: var(--radius-full);
    background: rgb(0 0 0 / 0.65);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    pointer-events: none;
    z-index: 2;
  }
  .held-speed {
    position: absolute;
    top: calc(16px + env(safe-area-inset-top, 0px));
    left: 50%;
    translate: -50%;
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 40px;
    padding: 0 16px;
    border-radius: var(--radius-full);
    background: color-mix(in srgb, var(--surface-3) 72%, transparent);
    font-size: var(--fs-body-lg);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
    pointer-events: none;
    z-index: 2;
    animation: pill-in 180ms cubic-bezier(0, 0, 0.2, 1);
  }
  .held-speed.under {
    top: calc(60px + max(10px, env(safe-area-inset-top, 0px)));
  }
  @keyframes pill-in {
    from {
      opacity: 0;
      scale: 0.9;
    }
  }
  /*
   * Centred by the letters and not by their line, which sits high at some zoom levels. Where the trim isn't known, the
   * low line height does most of it.
   */
  .held-speed .words {
    line-height: 1;
    text-box: trim-both cap alphabetic;
  }
  .held-speed .hint {
    color: rgb(255 255 255 / 0.75);
    font-size: var(--fs-body);
    font-weight: 500;
    animation: pill-in 180ms ease-out;
  }
  /* The icon has room beside its triangle, which would part the three. */
  .arrows {
    display: flex;
  }
  /* Each is lit at once when its turn comes, and dims as the next one's does. */
  .arrows span {
    display: flex;
    animation: arrow 750ms linear infinite;
  }
  /* Between them only: after the last it would take from the pill's own room at that end. */
  .arrows span + span {
    margin-left: -2.8px;
  }
  @keyframes arrow {
    33.33%,
    100% {
      opacity: 0.35;
    }
  }
  .pill.mid {
    top: 40%;
    font-size: var(--fs-title-lg);
  }
  .pill.mid small {
    font-size: var(--fs-body);
    color: rgb(255 255 255 / 0.75);
  }
  .level {
    position: absolute;
    top: 50%;
    transform: translateY(-50%);
    z-index: 2;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 8px;
    padding: 16px 10px 12px;
    border-radius: 20px;
    /* A light tint: it often stands half over the picture and half over the black beside it. */
    background: color-mix(in srgb, var(--surface-3) 72%, transparent);
    pointer-events: none;
  }
  .level.at-left {
    left: calc(40px + env(safe-area-inset-left, 0px));
  }
  .level.at-right {
    right: calc(40px + env(safe-area-inset-right, 0px));
  }
  .meter {
    display: flex;
    flex-direction: column;
    justify-content: flex-end;
    width: 6px;
    height: 120px;
    border-radius: 3px;
    background: rgb(255 255 255 / 0.25);
    overflow: hidden;
  }
  .meter span {
    border-radius: 3px;
    background: var(--accent);
  }
  .tap-seek {
    position: absolute;
    top: 50%;
    transform: translateY(-50%);
    padding: 12px 18px;
    border-radius: var(--radius-full);
    background: rgb(255 255 255 / 0.16);
    font-weight: 700;
    font-size: var(--fs-title);
    pointer-events: none;
  }
  .tap-seek.left {
    left: 12%;
  }
  .tap-seek.right {
    right: 12%;
  }

  /* Minimised: a floating window above the tab bar, so the app stays usable underneath. */
  .player.mini {
    inset: auto 12px calc(var(--nav-h) + var(--safe-b) + 12px + var(--lift, 0px)) auto;
    width: min(320px, calc(100vw - 24px));
    aspect-ratio: 16 / 9;
    border-radius: var(--radius);
    box-shadow:
      0 0 0 1px var(--line),
      0 12px 32px rgb(0 0 0 / 0.55);
    cursor: default;
  }
  .player.mini.above-bar {
    bottom: calc(var(--nav-h) + var(--bar-h) + var(--safe-b) + 20px + var(--lift, 0px));
  }
  .player.mini.left {
    left: 12px;
    right: auto;
  }
  .player.mini.dragging {
    cursor: grabbing;
  }
  .player.mini .subs {
    bottom: 22%;
    font-size: calc(var(--sub-scale) * 11px);
    transition: none;
  }
  .player.mini .center-status span {
    display: none;
  }
  .player.mini .spinner.big {
    width: 28px;
    height: 28px;
    border-width: 2px;
  }
  .mini-hit {
    position: absolute;
    inset: 0;
    cursor: grab;
    touch-action: none;
  }
  .player.dragging .mini-hit {
    cursor: grabbing;
  }
  .mini-close {
    position: absolute;
    top: 6px;
    right: 6px;
    width: 32px;
    height: 32px;
    display: grid;
    place-items: center;
    border-radius: 50%;
    color: #fff;
    background: rgb(0 0 0 / 0.55);
    backdrop-filter: blur(6px);
    transition: background-color 150ms ease;
  }
  /* A 44px target around the 32px circle. */
  .mini-close::after {
    content: "";
    position: absolute;
    inset: -6px;
  }
  .mini-close:hover {
    background: rgb(0 0 0 / 0.8);
  }
  .mini-bar {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 3px;
    display: flex;
    align-items: center;
    gap: 2px;
    padding: 14px 4px 0 10px;
    background: linear-gradient(to top, rgb(0 0 0 / 0.8), transparent);
    pointer-events: none;
  }
  .mini-bar > * {
    pointer-events: auto;
  }
  .mini-text {
    flex: 1;
    min-width: 0;
    pointer-events: none;
  }
  .mini-text .title {
    font-size: var(--fs-body-sm);
  }
  .mini-text .sub {
    font-size: var(--fs-sm);
  }
  .mini-bar .icon {
    width: 44px;
    height: 44px;
  }
  .mini-line {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    height: 3px;
    background: rgb(255 255 255 / 0.25);
    pointer-events: none;
  }
  .mini-line > div {
    height: 100%;
    background: var(--accent);
  }

  /* A phone held upright has no room for the title between the buttons, and height to spare under them. */
  @container (max-width: 599px) and (min-height: 480px) {
    .top {
      flex-wrap: wrap;
    }
    .titles {
      order: 1;
      flex-basis: 100%;
      min-height: 0;
      margin: 4px 0 0;
    }
    .titles .title:not(.whole) {
      display: -webkit-box;
      -webkit-box-orient: vertical;
      -webkit-line-clamp: 2;
      line-clamp: 2;
      white-space: normal;
    }
  }

  /* A large player, whatever the window around it. */
  @container (min-width: 900px) {
    .top {
      padding-top: max(16px, env(safe-area-inset-top));
    }
    .titles .title {
      font-size: var(--fs-title-lg);
      line-height: 28px;
    }
    .icon.play :global(svg) {
      width: 44px;
      height: 44px;
    }
    .icon.mid :global(svg) {
      width: 30px;
      height: 30px;
    }
  }

  @media (min-width: 900px) {
    .player.mini {
      right: 20px;
      bottom: calc(20px + var(--lift, 0px));
      width: 360px;
    }
    .player.mini.left {
      left: 20px;
      right: auto;
    }
    .player.mini.above-bar {
      bottom: calc(var(--bar-h) + 28px + var(--lift, 0px));
    }
  }
  @media (max-width: 700px) {
    .action:not(.size) span {
      display: none;
    }
    .action {
      justify-content: center;
      min-width: 44px;
      min-height: 44px;
    }
    /* One row for all of them, even on the narrowest phones. */
    .actions {
      flex-wrap: nowrap;
      gap: 0;
    }
    .actions > button {
      flex: 0 1 44px;
      min-width: 0;
      padding: 0;
    }
    .volume-bar {
      display: none;
    }
    .icon.play {
      width: 64px;
      height: 64px;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .held-speed,
    .held-speed .hint,
    .arrows span,
    .stage,
    .chrome,
    .volume-bar .track,
    .subs,
    .prompts,
    .middle {
      transition: none;
    }
    .icon:active:not(:disabled) {
      transform: none;
    }
  }
</style>
