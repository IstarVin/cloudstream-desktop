import { createQuery } from "@tanstack/svelte-query";
import { api } from "./api";

/**
 * The library list a title is saved in, for the badge on its card. Every card shares the one query, and a failed one
 * just means no badges. Call while a component is being set up.
 */
export function useSavedList(
  title: () => { provider: string; url: string },
  wanted: () => boolean,
): () => string | undefined {
  const bookmarks = createQuery(() => ({
    queryKey: ["bookmarks"],
    queryFn: api.bookmarks,
    enabled: wanted(),
    // Cards mount all the time; saving a title invalidates the list anyway.
    staleTime: 60_000,
  }));
  return () => {
    if (!wanted()) return undefined;
    const { provider, url } = title();
    return bookmarks.data?.find((b) => b.provider === provider && b.url === url)?.list;
  };
}
