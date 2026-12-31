<script lang="ts">
  import { page } from "$app/state";
  import { createInfiniteQuery } from "@tanstack/svelte-query";
  import { ArrowLeft } from "@lucide/svelte";
  import { homePagesOptions, mergeHomeRows } from "#lib/home";
  import Poster from "#lib/components/Poster.svelte";
  import LoadError from "#lib/components/LoadError.svelte";
  import LoadingSkeleton from "#lib/components/LoadingSkeleton.svelte";
  import InfiniteLoader from "#lib/components/InfiniteLoader.svelte";

  const provider = $derived(page.url.searchParams.get("provider") ?? "");
  const sectionParam = $derived(page.url.searchParams.get("section"));
  const section = $derived(Number(sectionParam));
  const rowName = $derived(page.url.searchParams.get("row") ?? "");
  const name = $derived(page.url.searchParams.get("name") || rowName || "Titles");
  const valid = $derived(
    !!provider &&
      sectionParam !== null &&
      /^\d+$/.test(sectionParam) &&
      Number.isSafeInteger(section),
  );

  const titles = createInfiniteQuery(() => ({
    ...homePagesOptions(provider, section),
    enabled: valid,
  }));

  const row = $derived(mergeHomeRows(titles.data?.pages ?? []).find((r) => r.name === rowName));
  // Until the titles are in, the link says which shape they have.
  const horizontal = $derived(row?.horizontal ?? page.url.searchParams.get("horizontal") === "1");
  const items = $derived(row?.items ?? []);

  function loadMore() {
    if (titles.hasNextPage && !titles.isFetching)
      void titles.fetchNextPage({ cancelRefetch: false });
  }
</script>

<svelte:head>
  <title>{name} · Cloudstream</title>
</svelte:head>

<div class="page">
  <a class="back" href="/"
    ><ArrowLeft size={18} strokeWidth={1.8} aria-hidden="true" /> Back to home</a
  >
  <div class="page-heading">
    <h1 class="page-title">{name}</h1>
    <p>{provider}</p>
  </div>

  {#if !valid}
    <p class="muted">
      This section link is incomplete. Return home and choose “View all” from a section.
    </p>
  {:else if titles.isPending}
    <LoadingSkeleton variant="grid" {horizontal} />
  {:else if titles.isError && !titles.data}
    <LoadError
      block
      title="Couldn't load this section"
      message={titles.error?.message}
      onretry={() => titles.refetch()}
    />
  {:else}
    <div class={["poster-grid", { horizontal }]} aria-busy={titles.isFetchingNextPage}>
      {#each items as item (JSON.stringify([item.provider, item.url]))}
        <Poster
          provider={item.provider}
          url={item.url}
          name={item.name}
          poster={item.poster}
          {horizontal}
          meta={item.year ? String(item.year) : ""}
          quality={item.quality}
        />
      {/each}
    </div>

    <div class="pagination">
      <p class="muted" role="status">
        {#if titles.isFetchingNextPage}
          Loading more titles…
        {:else if !items.length}
          No titles in this section yet.
        {:else}
          {items.length}
          {items.length === 1 ? "title" : "titles"}{titles.hasNextPage
            ? " loaded"
            : " · All loaded"}
        {/if}
      </p>
      <InfiniteLoader
        hasNext={titles.hasNextPage}
        loading={titles.isFetching}
        error={titles.isFetchNextPageError ? titles.error?.message : null}
        onloadmore={loadMore}
      />
    </div>
  {/if}
</div>

<style>
  .back {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-height: 44px;
    margin-bottom: 16px;
    color: var(--muted);
  }
  .back:hover {
    color: var(--text);
  }
  .pagination {
    margin-top: 32px;
    text-align: center;
  }
  .pagination p {
    margin: 0 0 16px;
  }
</style>
