# Repository Guidelines

These guidelines incorporate DARTS Best Practices (Backend) alongside the existing HMCTS standards and repository conventions.

## Project Structure & Module Organization

`src/main/java` houses the Spring Boot app (root package `uk.gov.hmcts.darts`) across the standard layers:

- `**/controller` / `**/api`: HTTP entry points.
- `**/service`: business logic / orchestration.
- `common/repository`: shared persistence (Spring Data / JDBC); keep JPA repositories under `uk.gov.hmcts.darts.common.repository`.
- `**/entity`: JPA entities.
- `**/config`: Spring configuration.
- `**/util`: shared helpers (check before adding new utilities).

Core Flyway migrations live under `src/main/resources/db/migration/common` and `src/main/resources/db/migration/postgres`; profile-specific overlays live under
`src/main/resources/db/migration/dev`, `src/main/resources/db/migration/local`, and `src/main/resources/db/migration/h2`.
Reference-only production manual data fixes live under `src/main/resources/db/reference/manual-data-fixes`; do not treat them as Flyway migrations.

OpenAPI specs live under `src/main/resources/openapi`. They are processed + versioned into `build/processedSpecs/` and server stubs are generated into
`build/generated/openapi/src/main/java` (wired into the `main` source set).
When adding a new OAS definition, also update `index.html` so the GitHub Pages Swagger UI can list it.

Tests are split across Gradle source sets:

- `src/test/java` (unit)
- `src/testCommon/java` (shared test helpers)
- `src/integrationTest/java`
- `src/functionalTest/java`
- `src/smokeTest/java`

Each source set has a matching resources directory (`src/test/resources`, `src/testCommon/resources`, `src/integrationTest/resources`,
`src/functionalTest/resources`, `src/smokeTest/resources`) for profile YAML, WireMock data, and suite-specific fixtures.
Shared test data helpers and entity builders live under `src/testCommon/java/uk/gov/hmcts/darts/test/common`; prefer extending these over duplicating setup.

Automated task framework code lives under `src/main/java/uk/gov/hmcts/darts/task`: task names in `task/api/AutomatedTaskName`, config classes in
`task/config`, and lockable runners in `task/runner/impl`. Reusable agent workflows live under `skills/`; use
`skills/automated-task-generator/automated-task-generator.md` when adding a new automated task.

Operational assets stay in `charts/`, `config/`, and `infrastructure/`. Helper scripts live under `bin/`. Docker Compose files live in the repository root.

## Getting Started (Local)

Prerequisites (see `README.md` for full detail):

- Java 25
- ffmpeg
- redis
- Optional: Azurite for local Azure Storage testing

Environment variables are required for functional tests and some local runs. Values live in Azure Key Vault; use:

- `source bin/secrets-stg.sh` (shell exports)
- `source bin/secrets-stg-environment.sh` (IDE run configs)

Do not commit secrets. See `README.md` for the full variable list and setup steps.

Local run (minimal path):

- Start redis via Docker: `docker compose -f docker-compose-local.yml up darts-redis`
- Run the service via IntelliJ or `./gradlew bootRun` with `spring.profiles.active=local`

For a full stack in Docker (API + dependencies), use `./bin/dcup` or `./bin/run-in-docker.sh`.
`docker-compose-local.yml` provides Postgres 16, Redis 8.8, Azurite blob storage, `darts-gateway`, and `darts-stub-services` for local parity.

## Build, Test, and Development Commands

- `./gradlew build`: compiles, runs unit tests, and produces the service artifact; use before PRs.
- `./gradlew check`: runs static analysis + unit tests (what CI typically expects as a baseline). Note: this project finalizes `check` by running
  the `integration` test task.
- `./gradlew integration`: runs integration tests (source set `integrationTest`). Add `--tests 'Pattern'` to focus.
- `./gradlew functional`: runs functional tests (source set `functionalTest`). Add `--tests 'Pattern'` to focus.
- `./gradlew smoke`: runs smoke tests (source set `smokeTest`). Add `--tests 'Pattern'` to focus.
- `./gradlew jacocoTestReport`: refreshes coverage for Sonar; rerun after touching logic-heavy classes.
- `./gradlew runAllStyleChecks`: runs Checkstyle + PMD across all source sets (handy before pushing formatting-heavy changes).
- `./gradlew dependencyCheckAnalyze`: OWASP dependency check for known vulnerabilities (CVE scan).
- `./bin/run-in-docker.sh -h`: shows Docker Compose flags for parity checks.

Database migrations:

- `./gradlew migratePostgresDatabase -Pdburl=<host:port/db>`
- `./gradlew cleanPostgresDatabase -Pdburl=<host:port/db>` (requires temporarily setting `flyway.cleanDisabled = false` in `build.gradle`)

OpenAPI generation:

- `./gradlew openApiGenerate<SpecName>` (one task per yaml under `src/main/resources/openapi`, excluding `problem.yaml`)

OpenAPI validation:

- `lint-openapi "src/main/resources/openapi/**/*.yaml"`
- IBM OpenAPI validator + Spectral are used (see `README.md` for installation links)

## Spring Profiles

- `local`: local development with `docker-compose-local.yml`
- `intTest`: integration tests (embedded db, mocks; security disabled)
- `functionalTest`: functional tests against deployed environment
- `h2db`: H2-backed test profile used alongside `intTest` / `functionalTest`
- `in-memory-caching`: simple cache profile used by integration tests and local runs when Redis is not desired
- `smoke`: smoke tests (source set `smokeTest`)
- `dets`: DETS-specific configuration (`src/main/resources/application-dets.yaml`)
- `dev`: PR environment configuration

## Coding Style & Naming Conventions

Target Java 25 with Spring Boot 3.5.16 and Lombok. Gradle explicitly runs Checkstyle and PMD, and Java compilation uses `-Xlint:unchecked -Werror`:
4-space indentation, 160-character lines, fail-fast warnings.

Code style in this repo is effectively:

- 4-space indentation for Java.
- Preferred max line length is **160** (see `config/checkstyle/checkstyle.xml` and `.idea/codeStyles/project.xml`).
- Avoid wildcard imports; keep imports ordered per IntelliJ scheme.
- Use descriptive variable names that make the value's type or purpose explicit. `var` is allowed, but the variable name must remain clear without an
  explicit type declaration: prefer `var caseLinkImportEntity = ...` over `var entity = ...`. Apply this to production code and tests.
- Prefer explicit types when a value's type is not obvious. Use `var` thoughtfully where the type is clear from a constructor or literal; avoid hiding the
  return type of a method or builder call when that makes the code harder to understand.
- Use Java streams for straightforward transformations and filtering. Prefer ordinary control flow for complex, multi-line logic when it improves
  readability and debugging.

Use final collaborators with constructor injection, preferably Lombok's `@RequiredArgsConstructor`, and `@Slf4j` for logging. Avoid dependency field injection
in production classes; `@Autowired` field injection is acceptable in Spring tests. Packages use lowercase dot notation (root `uk.gov.hmcts.darts`);
classes/enums stay PascalCase and beans end with `Service`, `Controller`, or `Repository`.

Program to service interfaces. Define service contracts in the owning domain's `service` package and implement them as `*ServiceImpl` classes in
`service.impl`. Controllers and collaborating services must inject the interfaces. Keep Spring service and transaction annotations on the implementations.
Unit tests should test the implementation class and mock collaborating services through their interfaces.

For DTO/entity mapping, prefer existing MapStruct mappers under `**/mapper` with `@Mapper(componentModel = "spring")` over hand-written conversion logic.

For external HTTP integrations, follow the existing Spring Cloud OpenFeign client pattern under `**/client` (for example
`event/client/DartsGatewayClient.java`, `common/service/bankholidays/BankHolidaysApi.java`, and `arm/client/version/**`) rather than creating ad-hoc HTTP
clients.

Agents must consult the active Checkstyle profile (`config/checkstyle/checkstyle.xml`) and the JetBrains scheme (`.idea/codeStyles/project.xml`) when generating
code so formatting, imports, and annotations align with what CI enforces.

ORM entities should default to `FetchType.LAZY`; when richer graphs are required, define JPA entity graphs or DTO projections rather than flipping associations
to eager.

For new validation components, use the shared `uk.gov.hmcts.darts.common.component.validation.Validator<T>` interface and implement its `validate(T)`
contract. Reuse existing validators where applicable. Validation failures must use `DartsApiException` with a domain API error, following the pattern below.

### API Error Handling for New Endpoints

- New endpoints must use the established API error pattern: throw `DartsApiException` with a domain error enum implementing `DartsApiError`
  (for example, `throw new DartsApiException(CaseApiError.INVALID_FILE_TYPE);`). Do not create endpoint-specific custom exception classes for validation or
  business errors.
- Define new error codes and titles in the relevant OpenAPI specification, then map the generated values and appropriate HTTP status in the domain API error
  enum. Document the endpoint's error responses in the specification.
- Throw these exceptions from services or validators and let the existing global exception handler generate the standard problem response. Preserve the original
  cause when wrapping an underlying failure in `DartsApiException`.
- Test the error enum carried by `DartsApiException` and the HTTP status, error type, and title returned by the endpoint.

Repository lookups returning a single entity or projection should return `Optional<>`; collection queries should return empty collections when no rows match.
Use `getReferenceById()` when constructing a relationship from an existing ID without inspecting or changing the referenced entity. Use `findById()` when
the entity's state must be read or changed, and remember that obtaining a reference does not check whether the ID exists.

## OpenAPI Design

- Choose the narrowest datatype that models the input, such as a boolean for a flag or an enum for a fixed set of values.
- Declare input types, formats, allowed values, and size constraints in OpenAPI so validation can run before the controller method executes. Base constraints
  on the API contract rather than inventing limits.
- Use `minItems` / `maxItems` for array sizes and `minLength` / `maxLength` for string lengths. Represent dates as `type: string` with the appropriate `date`
  or `date-time` format.
- Reuse generated validation and the global HMCTS handlers instead of duplicating those checks in application code.

## Testing Guidelines

JUnit 5 backs unit, integration, functional, and smoke tests. Mirror source packages and name test classes `*Test`.

Keep Jacoco coverage green in Sonar; justify any exclusions in `build.gradle` and the PR description. Before submitting cross-cutting changes, run at minimum:

- `./gradlew check` (includes static analysis + unit tests and triggers `integration` afterwards)
- plus any relevant focused suite (`functional` / `smoke`) depending on the feature.

- **Must-unit-test logic that hides bugs:** branching/conditionals, business rules, calculations, validation (including cross-field), error handling, mapping
  layers, security checks, helpers, caching decisions, and ID/correlation logic.
- Skip trivial getters/setters, data records, generated OpenAPI models/clients, or one-line delegators with no decision logic.
- Target branch coverage for decision-heavy code; use parameterised tests for boundaries, property tests for round-trip mappers, and cover both happy/unhappy
  paths.
- Mock external dependencies (repos, clients, UUID/time sources) to keep tests fast and deterministic.
- Name tests `methodName_shouldExpectedBehaviour_whenConditions`, following DARTS Backend Best Practices. Start with the entry point being tested, then state
  the expected behaviour and conditions, separating the BDD sections with underscores. For example:
  `getJwkSource_shouldThrowAuthenticationException_whenJwkSetUriIsInvalid`.
- Keep test names consistent with what the test actually does. For complex scenarios, use a concise BDD method name and a descriptive BDD `@DisplayName`,
  preferably a multiline text block. The display name must capture the entry point, expectations, and conditions because reports may hide the method name.
- Instantiate the class under test explicitly with its constructor and mocked collaborators. `@Mock` fields are fine; prefer explicit construction over
  `@InjectMocks` so missing constructor dependencies are caught at compile time.
- For asynchronous assertions, use bounded Awaitility polling or the existing `AwaitabilityUtil` helpers instead of fixed `Thread.sleep()` calls. Prefer
  polling for a positive completion condition over waiting to prove that something has not happened.
- Populate a clean database with only the state required for each integration test. Prefer `IntegrationBase` or its existing specialised subclasses and reuse
  their database and external-system stubbing facilities. Add general-purpose helpers to shared support; keep scenario-specific setup local to the test.
- For complex scenarios, keep the method name concise and add a multiline `@DisplayName` using Java text blocks. The display name must describe the entrypoint,
  `SHOULD` expectations and `WHEN` conditions in full, using indented `AND` clauses where helpful. Reports may show only the display name, so it must
  communicate
  the complete test intent without relying on the method name.

## Code Review Guidance for Agents

- Review format: `"[Severity]: <Rule>\nProblem: ...\nWhy: ...\nFix: ..."` so comments stay actionable.
- **P0 blockers:** security flaws (auth gaps, SQL injection risk), data corruption, or behaviour regressions such as missing transaction boundaries or unchecked
  nulls. Halt the review and request a fix.
- **P1 high risk:** concurrency bugs, resource leaks, inefficient repository usage (N+1 queries, full scans), or logging sensitive data. Flag with remediation
  steps and confirm targeted tests exist.
- **P2 advisory:** naming, duplicate code, or documentation gaps—note these only when they clarify future work.
- Prefer descriptive names over abbreviations for classes, methods, and variables.
- Prefer clarity over terseness: avoid dense one-liners or deep nesting that hurts readability.
- Flag solutions that diverge from established HMCTS patterns for layering, naming, or error handling.
- Avoid duplicating validation already enforced by OpenAPI constraints or global HMCTS handlers; confirm the correct HMCTS exception type/mapper is used.
- Prefer shared validators/handlers over bespoke checks when behavior already exists.
- Prefer small, deterministic examples (e.g., reference `src/main/java/...Service`) and remind contributors to run local Checkstyle/PMD (`./gradlew check`)
  before asking for re-review.
- Reviewers should call out duplicated logic and suggest extraction to shared utilities when the same transformation, validation, or formatting exists in
  multiple services; always check `src/main/java/**/util` for an existing helper before reimplementing, and propose moving new reusable methods there.

## Green Coding & Efficiency

- Push work to the data layer: use repository queries with pagination or projections instead of loading entire tables into memory.
- Reuse Spring-managed clients (`JdbcTemplate`, `WebClient`, `ObjectMapper`) rather than creating per-request instances; close any manual resources via
  `try-with-resources`.
- Prefer `java.io` streams and stream-capable SDK methods for large audio or binary payloads instead of loading complete files into memory. When changing
  large-file flows, profile representative large files locally to confirm intermediate libraries do not buffer the entire payload.
- Avoid chatty remote calls—reuse the Spring Cache layer (Redis when enabled, ConcurrentMap fallback locally) for reference data instead of inventing bespoke
  caches.
- Mark read flows as `@Transactional(readOnly = true)` and prefer async event handling over busy polling to reduce locking and CPU usage.
- Keep logs purposeful (INFO for lifecycle, DEBUG for noise) and strip large payloads unless explicitly needed.

## Tech Decisions & References

- Hibernate entities must lazy load by default; when richer object graphs are required use named entity graphs or DTO projections, not eager joins.
- Per TD.44 (“Coded value display names”), persist coded values and map them to human-readable strings in the Java layer before returning responses; avoid
  bespoke database tables or UI-only mappings unless the Tech Decisions Register says otherwise.
- When unsure, check the DARTS Confluence Tech Decision Register (TD.* links) and raise deviations early so code review can flag anything “off piste.”
- Mention applicable TDR IDs in PR descriptions when implementing or diverging from a decision.
- Automated tasks use the DARTS `AbstractLockableAutomatedTask` pattern with ShedLock-backed locking. Keep runners thin (scheduling, lock/batch lookup, and
  delegation), put business logic in the owning domain service, and keep `application.yaml` `darts.automated.task.<task-name>.system-user-email` / `lock.*`
  aligned with the Flyway `automated_task` and `user_account` rows.

## Definition of Done – Code Quality & Best Practice

- Each class owns one responsibility you can describe in a sentence; keep members cohesive and extract collaborators when logic diverges.
- Prefer classes under ~500 lines and methods under ~50 lines; when code grows, extract expressive helpers.
- Maintain the layer flow `controller → service → repository → domain/DTO`; only annotate beans that belong in each layer and avoid ad-hoc `@Autowired` usage.
- Expose reusable feature functionality through the owning feature's non-HTTP API interface rather than coupling other features directly to its internals.
- Limit `@Transactional` to service methods that set a boundary, keeping scopes small and purposeful.
- Log deliberately: DEBUG for flow, INFO for lifecycle or key state changes, WARN/ERROR for problems; omit sensitive payloads.
- Reuse utilities via dedicated helpers instead of cloning logic; inspect existing `.util` packages for candidates before writing new code, and when a method
  could help other features, add it to the relevant util class and refactor callers.

## Commit & Pull Request Guidelines

Follow the repo log style: prefix messages with a ticket or imperative (`PO-896`, `fix(deps)`, `refactor:`) and keep them concise. Squash WIP commits so each
change set is coherent and self-explanatory. PRs need a short description, linked Jira reference, and a tests-evidence checklist; include screenshots or API
traces when responses or docs change. Confirm CI (Gradle, Sonar, Docker) is green before requesting review.

For major and minor Renovate upgrades, review the release notes and inspect the affected code for compatibility. Before merging, log into the PR's deployed
preview and exercise the flows affected by the dependency changes. Record the validation evidence in the PR.

## Security & Configuration Tips

Do not commit secrets such as `AAD_CLIENT_ID` or `AAD_CLIENT_SECRET`; source them from the local secret manager or Vault.

## Troubleshooting

- OpenAPI generator warnings are expected during local builds; see `build/reports/problems/problems-report.html` for Gradle problem details.
- For a clean local database, use `./bin/db-stg-to-local.sh` (bash script) or the Flyway tasks listed above.
- Docker cleanup: `docker-compose rm` (see `README.md` for guidance).
