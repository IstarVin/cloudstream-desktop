/** Cloudstream's `TvType` names in plain words; providers also use them as tags, in any case. */
const LABELS: Record<string, string> = {
  movie: "Movie",
  animemovie: "Anime movie",
  tvseries: "Series",
  cartoon: "Cartoon",
  anime: "Anime",
  ova: "OVA",
  asiandrama: "Asian drama",
  documentary: "Documentary",
  live: "Live",
  torrent: "Torrent",
  music: "Music",
  audiobook: "Audiobook",
  audio: "Audio",
  podcast: "Podcast",
  custommedia: "Other",
  others: "Other",
  nsfw: "NSFW",
};

/** How a title's type reads on screen: "TvSeries" is "Series". Anything unknown is shown as it came. */
export const typeLabel = (type: string): string => LABELS[type.toLowerCase()] ?? type;
