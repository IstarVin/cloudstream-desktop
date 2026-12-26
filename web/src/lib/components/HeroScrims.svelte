<!-- What a hero lays over its picture: dark at the top and, when wide, the page's colour at the start. -->
<div class="side"></div>
<div class="top"></div>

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
