---
title: For mod developers
description: Tell ItemGraph what moved in your storage, or ask it for a trail.
keywords: [api, developer, java, integration, preview, library, compile]
---

Your mod can do two things through the package `com.itemgraph.api`:

- **Report** an item movement that ItemGraph cannot see by itself, for example inside your own storage network.
- **Ask** for the flow of an item, a player or a container.

!!! warning "It is a preview"
    The API may change in any version. It is `PREVIEW_3` in ItemGraph {{ version() }}. Pin the version you build against, and check it at the start.

## Set it up

Put the ItemGraph jar into `libs/` and compile against it. There is no separate API file.

```gradle
dependencies {
    compileOnly files("libs/itemgraph-{{ version() }}-neoforge.jar")
}
```

Ask first if the versions fit:

```java
private static final int REQUIRED_ITEMGRAPH_API_VERSION = 3;

ApiCompatibility compatibility =
        ItemGraphApi.negotiate(REQUIRED_ITEMGRAPH_API_VERSION);
if (!compatibility.compatible()) {
    LOGGER.error("ItemGraph integration disabled: {}", compatibility.message());
    return;
}
```

## The rules

- **Report only what really happened.** No simulated, cancelled or planned transfers.
- **You report facts, never conclusions.** ItemGraph draws those itself.
- **You get an answer every time:** accepted, or rejected with a reason. `EXCLUDED_BY_SERVER` means that the owner left this out.
- **It never blocks the server.** Writing and searching happen in the background.

## Read more

- [The full API document](https://github.com/DurdeuVlad/itemgraph/blob/v{{ version() }}/docs/API.md) with every method
- [An example mod that compiles](https://github.com/DurdeuVlad/itemgraph/tree/v{{ version() }}/examples/api-consumer)
