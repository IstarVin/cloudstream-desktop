import { getContext, setContext } from "svelte";

const KEY = Symbol("group heading");
type Heading = "h2" | "h3";

/** The heading level for the groups below, one under the page's own title. */
export const setGroupHeading = (level: () => Heading) => setContext(KEY, level);
export const groupHeading = () => getContext<(() => Heading) | undefined>(KEY) ?? (() => "h3");
