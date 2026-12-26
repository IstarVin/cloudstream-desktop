<script lang="ts">
  import type { Snippet } from "svelte";
  import {
    Check,
    ChevronDown,
    Layers,
    Search,
    X,
    Sparkles,
    Film,
    Tv,
    Drama,
    Smile,
    Clapperboard,
    Radio,
    Download,
    Shield,
    Ellipsis,
    Puzzle,
  } from "@lucide/svelte";
  import { CONTENT_TYPES, contentTypeLabels, matchesContentType } from "../content-types";
  import type { Provider } from "../types";

  let {
    providers,
    current,
    onchoose,
    aside,
  }: {
    providers: Provider[];
    current: Provider | undefined;
    onchoose: (name: string) => void;
    /** What stands beside the source. */
    aside?: Snippet;
  } = $props();

  const categoryIcons = {
    anime: Sparkles,
    movies: Film,
    series: Tv,
    drama: Drama,
    cartoons: Smile,
    documentaries: Clapperboard,
    live: Radio,
    torrent: Download,
    adult: Shield,
    other: Ellipsis,
  };

  const id = $props.id();
  let open = $state(false);
  let query = $state("");
  let contentTypes = $state<string[]>([]);
  let trigger: HTMLButtonElement;
  let field = $state<HTMLInputElement>();
  const filters = $derived(
    CONTENT_TYPES.filter((group) => providers.some((p) => matchesContentType(p.types, group.id))),
  );
  const hasFilters = $derived(contentTypes.length > 0 || query.trim() !== "");
  /** The list waits for a type or a search, unless there is no type to choose. */
  const waiting = $derived(!hasFilters && filters.length > 0);
  const matching = $derived(
    providers.filter(
      (p) =>
        !waiting &&
        (!contentTypes.length || contentTypes.some((type) => matchesContentType(p.types, type))),
    ),
  );
  const selectedLabels = $derived(
    CONTENT_TYPES.filter((group) => contentTypes.includes(group.id))
      .map((group) => group.label)
      .join(", "),
  );
  const visible = $derived(
    matching
      .filter((p) =>
        `${p.name} ${p.plugin} ${language(p.lang)}`
          .toLocaleLowerCase()
          .includes(query.trim().toLocaleLowerCase()),
      )
      .toSorted((a, b) => a.name.localeCompare(b.name)),
  );

  const languageNames = new Intl.DisplayNames(["en"], { type: "language" });
  function language(code: string) {
    if (!code) return "Unknown language";
    try {
      return languageNames.of(code) ?? code;
    } catch {
      return code;
    }
  }

  function close() {
    open = false;
    trigger?.focus();
  }

  function choose(name: string) {
    onchoose(name);
    close();
  }

  /** Opens the list from elsewhere on the page. */
  export function show() {
    if (!open) toggle();
    trigger?.scrollIntoView({ block: "nearest" });
  }

  function readFilters(): string[] {
    try {
      const saved: unknown = JSON.parse(localStorage.getItem("home-provider-categories") ?? "[]");
      if (!Array.isArray(saved)) return [];
      return CONTENT_TYPES.filter((group) => saved.includes(group.id)).map((group) => group.id);
    } catch {
      return contentTypes;
    }
  }

  function setFilters(types: string[]) {
    contentTypes = types;
    try {
      localStorage.setItem("home-provider-categories", JSON.stringify(types));
    } catch {
      // Storage may be unavailable; filtering still works for this session.
    }
  }

  function toggleFilter(type: string) {
    setFilters(
      contentTypes.includes(type)
        ? contentTypes.filter((selected) => selected !== type)
        : [...contentTypes, type],
    );
  }

  /** The button goes with the filters, so the focus moves to the field. */
  function resetFilters() {
    query = "";
    setFilters([]);
    field?.focus();
  }

  function toggle() {
    if (!open) {
      query = "";
      contentTypes = readFilters();
    }
    open = !open;
  }
</script>

<svelte:window
  onkeydown={(e) => {
    if (open && e.key === "Escape" && !e.defaultPrevented) {
      e.preventDefault();
      close();
    }
  }}
/>

<section class="provider-picker" aria-label="Source selection">
  <div class="toolbar source-row">
    <div class="pill lit-edge">
      <button
        class="source-trigger"
        bind:this={trigger}
        aria-expanded={open}
        aria-controls="{id}-sources"
        onclick={toggle}
      >
        <span class="source-icon" aria-hidden="true">
          <Layers size={18} strokeWidth={1.8} />
          {#if current?.iconUrl}<img
              src={current.iconUrl}
              alt=""
              referrerpolicy="no-referrer"
              onerror={(e) => e.currentTarget.setAttribute("hidden", "")}
              onload={(e) => e.currentTarget.removeAttribute("hidden")}
            />{/if}
        </span>
        <span class="source-name" title={current?.name}>{current?.name ?? "Choose a source"}</span>
        {#if current}<span class="sr-only">, change source</span>{/if}
        <ChevronDown
          size={16}
          strokeWidth={2}
          class={open ? "chevron expanded" : "chevron"}
          aria-hidden="true"
        />
      </button>
      {#if aside}
        <span class="divider" aria-hidden="true"></span>
        <div class="aside">{@render aside()}</div>
      {/if}
    </div>
  </div>

  {#if open}
    <div
      class="source-browser lit-edge"
      id="{id}-sources"
      role="region"
      aria-label="Available sources"
    >
      <div class="search-row">
        <div class="search-box">
          <Search size={18} strokeWidth={1.8} aria-hidden="true" />
          <input
            type="search"
            placeholder="Find a source or plugin…"
            aria-label="Find a source or plugin"
            bind:value={query}
            bind:this={field}
            {@attach (input) => input.focus()}
          />
        </div>
        <button class="close" aria-label="Close source picker" onclick={close}
          ><X size={18} strokeWidth={1.8} aria-hidden="true" /></button
        >
      </div>
      <div class="filters" role="group" aria-label="Filter sources by content type">
        {#each filters as filter (filter.id)}
          {@const Icon = categoryIcons[filter.id]}
          <button
            class={["chip", { on: contentTypes.includes(filter.id) }]}
            aria-pressed={contentTypes.includes(filter.id)}
            onclick={() => toggleFilter(filter.id)}
          >
            <Icon size={14} strokeWidth={1.8} aria-hidden="true" />
            <span>{filter.label}</span>
          </button>
        {/each}
      </div>
      <div class="list-heading">
        <span role="status">
          {#if waiting}
            Choose a type or search to see sources
          {:else}
            {visible.length}
            {visible.length === 1 ? "source" : "sources"}{selectedLabels
              ? ` for ${selectedLabels}`
              : hasFilters
                ? " found"
                : " available"}
          {/if}
        </span>
        {#if hasFilters}
          <button class="reset" onclick={resetFilters}>Reset filters</button>
        {/if}
      </div>
      {#if visible.length}
        <ul class="source-list">
          {#each visible as provider (provider.name)}
            <li>
              <button
                class={["source-option", { selected: provider.name === current?.name }]}
                aria-pressed={provider.name === current?.name}
                onclick={() => choose(provider.name)}
              >
                <span class="source-icon small" aria-hidden="true">
                  <Layers size={19} strokeWidth={1.8} />
                  {#if provider.iconUrl}<img
                      src={provider.iconUrl}
                      alt=""
                      loading="lazy"
                      referrerpolicy="no-referrer"
                      onerror={(e) => e.currentTarget.setAttribute("hidden", "")}
                      onload={(e) => e.currentTarget.removeAttribute("hidden")}
                    />{/if}
                </span>
                <span class="option-text">
                  <span class="option-name">{provider.name}</span>
                  <span class="option-meta"
                    >{language(provider.lang)} · {contentTypeLabels(provider.types)}</span
                  >
                </span>
                {#if provider.name === current?.name}<Check
                    size={18}
                    strokeWidth={2}
                    aria-hidden="true"
                  /><span class="sr-only">Selected</span>{/if}
              </button>
            </li>
          {/each}
        </ul>
      {:else if !waiting}
        <div class="no-sources">
          <p>No sources match{query.trim() ? ` “${query.trim()}”` : " these categories"}.</p>
        </div>
      {/if}
      <div class="manage">
        <a class="manage-row" href="/settings/plugins">
          <span class="manage-icon">
            <Puzzle size={20} strokeWidth={1.8} aria-hidden="true" />
          </span>
          Manage plugins
        </a>
      </div>
    </div>
  {/if}
</section>

<style>
  .provider-picker {
    /* Behind a source's icon. Solid, for the icon covers the one that stands in for it. */
    --tile: var(--surface-3);
  }
  .toolbar {
    display: flex;
  }
  /* The source and its search in one pill, made like the navigation's. */
  .pill {
    position: relative;
    display: flex;
    align-items: center;
    min-width: 0;
    height: 48px;
    padding: 4px;
    border-radius: var(--radius-full);
    /* Only the page's glow is behind it, which is blurred already: letting it through is all the glass needs. */
    background: var(--pill-bg, rgb(255 255 255 / 0.08));
    -webkit-backdrop-filter: var(--pill-blur, none);
    backdrop-filter: var(--pill-blur, none);
    box-shadow: var(--pill-shadow, none);
  }
  .divider {
    flex-shrink: 0;
    width: 1px;
    height: 20px;
    margin-inline: 4px;
    background: rgb(255 255 255 / 0.14);
  }
  /* As wide as the name. */
  .source-trigger {
    position: relative;
    display: flex;
    align-items: center;
    gap: 10px;
    min-width: 0;
    max-width: var(--source-w);
    height: 40px;
    padding: 0 12px 0 6px;
    border-radius: var(--radius-full);
    text-align: left;
    transition: background-color 150ms;
  }
  /* A press on the pill's edge counts too. */
  .source-trigger::after {
    content: "";
    position: absolute;
    inset: -4px 0 -4px -4px;
  }
  .source-trigger:active,
  .source-trigger[aria-expanded="true"] {
    background: var(--accent-soft);
  }
  @media (hover: hover) {
    .source-trigger:not([aria-expanded="true"], :active):hover {
      background: rgb(255 255 255 / 0.07);
    }
  }
  .source-trigger:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  .source-trigger .source-icon {
    flex-basis: 28px;
    height: 28px;
    border-radius: 50%;
  }
  .source-trigger .source-icon img {
    padding: 0;
  }
  .source-icon {
    position: relative;
    display: grid;
    place-items: center;
    flex: 0 0 40px;
    height: 40px;
    color: var(--muted);
    background: var(--tile);
    border-radius: var(--radius-sm);
    overflow: hidden;
  }
  .source-icon img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    padding: 7px;
    object-fit: contain;
    background: var(--tile);
  }
  .option-text {
    display: flex;
    flex-direction: column;
    min-width: 0;
    flex: 1;
  }
  .source-name {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    font-size: var(--fs-body-lg);
    font-weight: 600;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  .source-trigger :global(.chevron) {
    flex-shrink: 0;
    color: var(--muted);
    transition: transform 180ms cubic-bezier(0.16, 1, 0.3, 1);
  }
  .source-trigger :global(.expanded) {
    transform: rotate(180deg);
  }
  /* As much room under the row as over it, and its sides in line with the sources'. */
  .manage {
    margin: 8px 0 -8px;
    padding: 8px 2px 0;
    border-top: 1px solid var(--line);
  }
  .manage-row {
    display: flex;
    align-items: center;
    gap: 10px;
    min-height: 48px;
    padding: 0 10px;
    border-radius: var(--radius-sm);
    font-size: var(--fs-body);
    font-weight: 600;
  }
  .manage-row:hover {
    background: var(--surface-2);
  }
  /* As wide as a source's icon, so the names line up. */
  .manage-icon {
    display: grid;
    place-items: center;
    flex: 0 0 34px;
    color: var(--muted);
  }
  .aside {
    flex: 0 1 auto;
    /* A width, not a basis, which the pill would leave out of its own. */
    width: var(--source-search-w);
    min-width: 0;
  }
  .filters {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 12px;
  }
  /* Lower than other chips, for there can be ten of them over the list. */
  .filters .chip {
    position: relative;
    min-height: 32px;
    padding: 0 11px;
    font-size: var(--fs-body-sm);
    line-height: 1;
    transition:
      background-color 160ms,
      border-color 160ms,
      color 160ms;
  }
  /* A press in the gap over or under a chip counts too. */
  .filters .chip::after {
    content: "";
    position: absolute;
    inset: -5px -1px;
  }
  .filters .chip span {
    display: block;
    line-height: 20px;
  }
  .filters .chip :global(svg) {
    display: block;
    flex: 0 0 14px;
  }
  .filters .chip:hover:not(.on) {
    border-color: var(--muted);
  }
  /* Clear glass like the pill, and so is what stands on it. The words are lighter for the lighter ground. */
  .source-browser {
    --surface-2: rgb(255 255 255 / 0.08);
    --surface-3: rgb(255 255 255 / 0.14);
    --muted: var(--on-glass);
    position: relative;
    margin-top: 16px;
    padding: 16px;
    border-radius: var(--radius);
    background: rgb(255 255 255 / 0.06);
  }
  .search-row {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  /* A filled pill like the chips under it, with a line only while it has the focus. */
  .search-box {
    display: flex;
    flex: 1;
    align-items: center;
    gap: 10px;
    min-width: 0;
    color: var(--muted);
    border: 1px solid transparent;
    background: var(--surface-2);
    border-radius: var(--radius-full);
    padding-inline: 16px;
  }
  .search-box:focus-within {
    border-color: var(--accent);
  }
  .search-box input {
    flex: 1;
    width: 100%;
    min-height: 44px;
    padding: 8px 0;
    background: none;
    border: 0;
    border-radius: 0;
    font-size: var(--fs-body-lg);
  }
  .search-box input:focus-visible {
    outline: none;
  }
  .close {
    display: grid;
    place-items: center;
    flex: 0 0 46px;
    height: 46px;
    background: var(--surface-2);
    border-radius: 50%;
  }
  .close:hover {
    background: var(--surface-3);
  }
  /* As high without the button, so that nothing moves when it comes. */
  .list-heading {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    min-height: 40px;
    margin-top: 4px;
    color: var(--muted);
    font-size: var(--fs-sm);
  }
  .reset {
    flex-shrink: 0;
    min-height: 40px;
    padding-inline: 8px;
    margin-right: -8px;
    border-radius: var(--radius-sm);
    color: var(--accent);
    font-size: var(--fs-body-sm);
    font-weight: 600;
  }
  .reset:hover {
    text-decoration: underline;
    text-underline-offset: 3px;
  }
  .source-list {
    list-style: none;
    margin: 0;
    padding: 2px;
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 4px 12px;
    max-height: 360px;
    overflow-y: auto;
    overscroll-behavior: contain;
  }
  .source-list li {
    min-width: 0;
  }
  .source-option {
    display: flex;
    align-items: center;
    gap: 10px;
    width: 100%;
    min-height: 68px;
    padding: 10px;
    border-radius: var(--radius-sm);
    text-align: left;
  }
  .source-option:hover {
    background: var(--surface-2);
  }
  .source-option.selected {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .source-icon.small {
    flex-basis: 34px;
    height: 34px;
  }
  .option-name {
    font-size: var(--fs-body);
    font-weight: 600;
    overflow-wrap: anywhere;
  }
  .option-meta {
    margin-top: 2px;
    color: var(--muted);
    font-size: var(--fs-sm);
    overflow-wrap: anywhere;
  }
  .selected .option-meta {
    color: var(--text);
  }
  .no-sources {
    padding: 20px 12px;
    text-align: center;
    color: var(--muted);
  }
  .no-sources p {
    margin: 0;
    overflow-wrap: anywhere;
  }
  @media (prefers-reduced-motion: reduce) {
    .filters .chip,
    .source-trigger,
    .source-trigger :global(.chevron) {
      transition: none;
    }
  }
  @media (max-width: 599px) {
    .pill {
      flex: 1;
    }
    .source-trigger {
      flex: 1;
      max-width: none;
    }
    .aside {
      flex: none;
      width: auto;
    }
    .source-browser {
      padding: 12px;
    }
    .manage {
      margin-bottom: -4px;
    }
    .source-list {
      grid-template-columns: minmax(0, 1fr);
      max-height: 320px;
    }
  }
  /* One row to swipe, out to the panel's edges. A mouse has no easy way along it, so there they wrap. */
  @media (max-width: 599px) and (pointer: coarse) {
    .filters {
      flex-wrap: nowrap;
      margin: 6px -12px -6px;
      padding: 6px 12px;
      overflow-x: auto;
      scroll-padding-inline: 12px;
      scrollbar-width: none;
    }
    .filters .chip::after {
      inset-block: -7px;
    }
  }
</style>
