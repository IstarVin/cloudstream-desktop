<!-- What a hero lays over its picture: dark at the top, the page's colour at the foot and, when wide, at the start. -->
<div class="side"></div>
<div class="top"></div>
<div class="melt"></div>

<style>
  .side {
    display: none;
  }
  .top {
    position: absolute;
    inset: 0 0 auto;
    height: 96px;
    background: linear-gradient(rgb(0 0 0 / 0.45), transparent);
  }
  .melt {
    position: absolute;
    inset: auto 0 0;
    height: min(320px, 75%);
    background: linear-gradient(
      transparent,
      color-mix(in srgb, var(--bg) 4%, transparent) 16%,
      color-mix(in srgb, var(--bg) 14%, transparent) 32%,
      color-mix(in srgb, var(--bg) 34%, transparent) 50%,
      color-mix(in srgb, var(--bg) 62%, transparent) 68%,
      color-mix(in srgb, var(--bg) 84%, transparent) 84%,
      var(--bg)
    );
  }
  @media (min-width: 768px) {
    .side {
      display: block;
      position: absolute;
      inset: 0;
      background: linear-gradient(
        90deg,
        color-mix(in srgb, var(--bg) 75%, transparent),
        transparent 60%
      );
    }
    .side:dir(rtl) {
      transform: scaleX(-1);
    }
  }
</style>
