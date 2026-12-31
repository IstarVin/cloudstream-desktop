<script lang="ts">
  import { untrack } from "svelte";
  import HomeShelf from "./HomeShelf.svelte";
  import { createInfiniteQuery } from "@tanstack/svelte-query";
  import { homePagesOptions, mergeHomeRows } from "../home";
  import type { HomeSection } from "../types";
  import InfiniteLoader from "./InfiniteLoader.svelte";
  import LoadError from "./LoadError.svelte";
  import LoadingSkeleton from "./LoadingSkeleton.svelte";
  import Poster from "./Poster.svelte";

  let {
    provider,
    section,
    eager = false,
    onresult,
  }: {
    provider: string;
    section: HomeSection;
    /** Fetch now, wherever the row is on the page. */
    eager?: boolean;
    /** The error message once it has failed, null once it has loaded, undefined while neither. */
    onresult?: (error: string | null | undefined) => void;
  } = $props();

  // Fetch the first page only when the section approaches the viewport.
  let visible = $state(false);
  function observeRow(element: HTMLElement) {
    const io = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) {
          visible = true;
          io.disconnect();
        }
      },
      { rootMargin: "400px" },
    );
    io.observe(element);
    return () => io.disconnect();
  }

  const row = createInfiniteQuery(() => ({
    ...homePagesOptions(provider, section.index),
    enabled: visible || eager,
  }));
  const rows = $derived(mergeHomeRows(row.data?.pages ?? []));

  $effect(() => {
    const result = row.data ? null : row.isError ? row.error.message : undefined;
    untrack(() => onresult?.(result));
  });

  function loadMore() {
    if (row.hasNextPage && !row.isFetching) void row.fetchNextPage({ cancelRefetch: false });
  }
</script>

<section {@attach observeRow}>
  {#if row.data}
    {#each rows as r (r.name)}
      {#if r.items.length}
        <HomeShelf
          title={r.name || section.name}
          href={`/home-section?${new URLSearchParams({
            provider,
            section: String(section.index),
            row: r.name,
            name: r.name || section.name,
            // So the page's placeholders have the right shape.
            ...(r.horizontal && { horizontal: "1" }),
          })}`}
        >
          {#each r.items as item (JSON.stringify([item.provider, item.url]))}
            <Poster
              provider={item.provider}
              url={item.url}
              name={item.name}
              poster={item.poster}
              horizontal={r.horizontal}
              meta={item.year ? String(item.year) : ""}
              quality={item.quality}
            />
          {/each}
          <InfiniteLoader
            hasNext={row.hasNextPage}
            loading={row.isFetching}
            error={row.isFetchNextPageError ? row.error?.message : null}
            horizontal
            onloadmore={loadMore}
          />
        </HomeShelf>
      {/if}
    {/each}
  {:else}
    <div class="shelf">
      <h2 class="shelf-title">{section.name}</h2>
      {#if row.isError}
        <LoadError
          title="Couldn't load this row"
          message={row.error?.message}
          onretry={() => row.refetch()}
        />
      {:else}
        <LoadingSkeleton horizontal={section.horizontal} />
      {/if}
    </div>
  {/if}
</section>
