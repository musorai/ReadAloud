# Pull Request

## Summary

<!-- What does this PR change and why? -->

## Checklist

- [ ] Unit tests pass (`./gradlew testDebugUnitTest`)
- [ ] The instrumented classes the change touches pass on an emulator (`./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=...`) when UI/DB/playback changed; the full suite runs only before a release
- [ ] **Every UI control added or changed has a row in the control matrix in `docs/e2e-testing.md` and a corresponding E2E test** (controls without a matrix row fail review)
- [ ] New user-facing strings added to both `values/strings.xml` and `values-ru/strings.xml`
- [ ] No secrets, keys, or personal data committed
- [ ] `IMPLEMENTATION_PLAN.md` task status updated if a phase task was completed

## Testing notes

<!-- How was this verified? On-device? Which flows? -->