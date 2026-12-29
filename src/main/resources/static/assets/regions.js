// BR-19: a page made of parts, each drawn again only when what it shows changed. What the PMO types, opens or scrolls stays.

/** parts: name → element. fillPart(element, content) puts new content in. */
export function createRegions(parts, fillPart) {
  const drawn = {};
  return {
    parts,
    /** shows: everything the part reads; build() makes the content. False when the part stays as it is. */
    draw(name, shows, build) {
      const now = JSON.stringify(shows);
      // a button that waits for the server or a choice not saved yet keeps its place; the next refresh tries again
      if (drawn[name] === now || parts[name].querySelector(".busy, .unsaved")) {
        return false;
      }
      drawn[name] = now;
      fillPart(parts[name], build());
      return true;
    },
    forget(name) {
      delete drawn[name];
    }
  };
}
