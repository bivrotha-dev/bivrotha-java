# Bivrotha Java SDK

Server-side Java client for sending consent-gated events to Bivrotha (Java 11+, zero dependencies).

```kotlin
// build.gradle.kts
implementation("com.bivrotha:bivrotha:0.1.0")
```

```java
import com.bivrotha.Bivrotha;
import java.util.Map;

Bivrotha bv = Bivrotha.builder()
        .baseUrl("https://edge.example.com")
        .apiKey(System.getenv("BIVROTHA_API_KEY"))
        .build();

bv.setConsent("analytics"); // fail-closed: nothing is sent before this
bv.track(new Bivrotha.Event("purchase", Map.of("value", 42), Bivrotha.Subject.account("u1"), "analytics"));
bv.identify(Bivrotha.Subject.account("u1"), new Bivrotha.Contact("a@b.com", null), null, null);
```

Tests: `gradle test` (JDK 11+).

Docs: https://bivrotha.com/docs

This repository is a read-only mirror of the SDK in the Bivrotha monorepo. Open issues here; changes land upstream and sync automatically.
