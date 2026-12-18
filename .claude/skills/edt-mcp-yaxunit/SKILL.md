---
name: edt-mcp-yaxunit
description: How to write and run YAXUnit unit tests for a 1C configuration through 1C:EDT + the EDT-MCP run_yaxunit_tests tool, including debug mode. Covers the three-piece setup (EDT plugin = IDE runner, YAxUnit.cfe engine in the infobase, a test extension that holds the tests), the test-module structure (ИсполняемыеСценарии + ЮТест asserts), and the run gotchas for this repo. Use when writing/running YAXUnit tests or setting YAXUnit up.
---

# EDT-MCP — YAXUnit (1C unit tests)

[YAXUnit](https://github.com/bia-technologies/yaxunit) is a unit-testing framework for 1C:Enterprise (Apache-2.0, bia-technologies). Tests are written in BSL, run by the platform via the `RunUnitTests` launch parameter, and produce a JUnit report. Use `run_yaxunit_tests` for both report and debug modes. Launch and update delegates may require a visible EDT workbench.

## Three pieces — without all three the tests do NOT run

| Piece | What it is | Where it lives |
|---|---|---|
| **EDT plugin** ([edt-test-runner](https://bia-technologies.github.io/edt-test-runner/)) | the IDE runner: "Run As… YAXUnit", the test tree, the green/red bar. **It does not execute tests itself.** | the EDT install (Help → Install New Software) |
| **Engine `YAxUnit.cfe`** | the test executor + the assertion library (`ЮТест`/`ЮТТесты`) + the `RunUnitTests` handler | **loaded as an extension into the infobase** |
| **Test extension** | your modules with the tests | an EDT configuration-extension project in the workspace, deployed into the same infobase |

> Common mistake: install only the EDT plugin and expect `run_yaxunit_tests` to work. Without `YAxUnit.cfe` in the infobase the `ЮТест` engine doesn't resolve at runtime — the run gives an empty/error result.

## Setup (one-time)

1. **EDT plugin** — install into EDT.
2. **Engine into the infobase** — load the existing `YAxUnit.cfe` from the
   [releases](https://github.com/bia-technologies/yaxunit/releases) with `infobase_extensions`
   `action="install"`, the exact engine `extensionName`, and an absolute `cfePath` on the EDT host.
   Resolve the base project's application with `get_applications`. Include `safeMode=false` and
   `protectionFromDangerousActions=false` in both preview and apply; authorize those effects explicitly.
   Review the write preview, then apply the same arguments with `confirm=true` and its `contentHash`
   as `expectedHash`, subject to user consent.
   Read the current tool guide for verification/backup requirements. The configuration can stay on support.
3. **Test extension** — create a new EDT project with
   `create_project(projectKind="extension", name="tests", baseProjectName=<base project>, prefix="tests_")`.
   No prebuilt `.cfe` is required for this new empty extension. Retain the returned `project` and wait for
   that exact project to become `ready` in `list_projects`; reconcile slow/unknown creation before retrying.
   - **Extension name = `tests`** — then `run_yaxunit_tests` with no filter finds it via the default `filter.extensions=["tests"]`. Any other name means always passing `extensions=["name"]`.
   - Prefix (`namePrefix`, e.g. `tests_`) — every native object of the extension must start with it.
4. **Deploy the test extension** — call `update_database` on the **base project's application**
   (`projectName=<base project>`, `applicationId=<from get_applications>`). Preview without `confirm`,
   keeping `terminateRunningClients=false`; review and authorize the base configuration and dependent
   extensions update, then apply the same arguments with `confirm=true`. Follow current help for consent,
   sessions and external changes. Verify `tests` with `infobase_extensions(action="list")` on the same
   base application. Creating the project alone does not deploy it or install the separate engine.
   This existing route needs no manual `ibcmd extension create` or manual `ibsrv` shutdown.

## Test-module structure

A test module is a **native CommonModule in the test extension**:
- Flags: `Сервер=Истина` (for server tests); **NOT** `Глобальный`, **NOT** `ВызовСервера`, no re-use. At least one context flag (Сервер or КлиентУправляемоеПриложение).
- The name starts with the extension prefix (e.g. `tests_SampleTests`).
- Registered in the extension's `Configuration.mdo` with `<commonModules>CommonModule.tests_SampleTests</commonModules>`.

Minimal module:
```bsl
#Region Public

// YAXUnit finds the test module by the exported ИсполняемыеСценарии() and calls it
// to collect the test set. Each .ДобавитьТест("Method") = an exported procedure below.
Процедура ИсполняемыеСценарии() Экспорт
    ЮТТесты.ДобавитьТестовыйНабор("Arithmetic")
        .ДобавитьТест("TwoPlusTwoIsFour");
    // Parameterization: one method, several input sets.
    ЮТТесты.ДобавитьТестовыйНабор("Parameterized")
        .ДобавитьТест("SumByParameters")
            .СПараметрами(2, 3, 5)
            .СПараметрами(0, 0, 0);
КонецПроцедуры

// Hook — runs before each test of the module. Per-test scratch state lives in
// ЮТест.КонтекстТеста() (also КонтекстТестовогоНабора / КонтекстМодуля).
Процедура ПередКаждымТестом() Экспорт
    ЮТест.КонтекстТеста().Вставить("Started", Истина);
КонецПроцедуры

Процедура TwoPlusTwoIsFour() Экспорт
    ЮТест.ОжидаетЧто(2 + 2).Равно(4);
КонецПроцедуры

Процедура SumByParameters(First, Second, Expected) Экспорт
    ЮТест.ОжидаетЧто(First + Second).Равно(Expected);
КонецПроцедуры

#EndRegion
```

Other hooks (by name, all exported, optional): `ПередВсемиТестамиМодуля` / `ПослеВсехТестовМодуля`, `ПередТестовымНабором` / `ПослеТестовогоНабора`, `ПередКаждымТестом` / `ПослеКаждогоТеста`. Registration: `.ДобавитьСерверныйТест` / `.ДобавитьКлиентскийТест` for a specific context; `.Тег("...")`, `.ВТранзакции()` on a suite/test.

## Asserts — `ЮТест.ОжидаетЧто(value [, message])`

Chain (each method takes an optional final parameter — the check description):
- equality/comparison: `.Равно` / `.НеРавно` / `.Больше` / `.БольшеИлиРавно` / `.Меньше` / `.МеньшеИлиРавно`;
- boolean/existence: `.ЭтоИстина` / `.ЭтоЛожь` / `.Заполнено` / `.НеЗаполнено` / `.ЭтоНеопределено` / `.Существует`;
- type: `.ИмеетТип("Число")` / `.ИмеетТип(Тип("Строка"))`;
- strings: `.Содержит` / `.НеСодержит` / `.НачинаетсяС` / `.ЗаканчиваетсяНа` / `.ИмеетДлину(N)` / `.СодержитСтрокуПоШаблону("regex")`;
- collections: `.ИмеетДлину(N)` / `.Содержит(Элемент)` / `.КаждыйЭлементСодержитСвойство("X")`;
- navigation: `.Свойство("Реквизит")` / `.Свойство("Товары[0].Номенклатура")` / `.Объект()`;
- exceptions: `ЮТест.ОжидаетЧто(Модуль).Метод("Имя").Параметр(X).ВыбрасываетИсключение("fragment")` (or `.НеВыбрасываетИсключение()`).

Unconditional: `ЮТест.Упал("why")`, `ЮТест.Пропустить("reason")`. The API is **Russian-only** (no English aliases).

## Running through MCP

- **`run_yaxunit_tests`** — starts a named job and waits up to `waitSeconds` seconds (0 to 45, default 45; `timeout` is its deprecated alias). A short run returns a Markdown JUnit report (plus `report.md`/`junit.xml` on disk). Filters (arrays; families AND-combined, values within a family OR-ed): `extensions`, `modules`, `tests` (format `Module.Method`), `tags`. With no filter — default `filter.extensions=["tests"]`. `tags` selects by the YAXUnit tags declared with `ЮТТесты.Тег(...)` — module-, suite- or test-level, case-insensitive, no exclusion syntax.
- **`run_yaxunit_tests(debug=true)`** — set a breakpoint first and select one test with `tests=["Module.Method"]`. Poll a Pending response via `get_job_status` until the launch handle arrives. Then call `wait_for_break`, inspect variables or step, and resume. The handle confirms a queued launch. Read `junitXml` after execution for the verdict. See the [debug procedure](../edt-mcp-testing/references/launch/run_yaxunit_tests.md#debug-a-single-test).

### Repo gotchas

- **A "TestConfiguration Thin Client" config without the `applicationId` attribute** — both `run_yaxunit_tests` and `update_database` now derive the target from the project instead of failing (`Pre-launch preparation failed: Application not found`): the launch tools fall back to the project's default application, `update_database` only to its SINGLE application, refusing when the project has several. **If it is refused:** run `update_database(projectName="TestConfiguration", applicationId=<from get_applications>, confirm=true)` explicitly, then `run_yaxunit_tests(launchConfigurationName="TestConfiguration Thin Client", updateBeforeLaunch=false)`.
- **`update_database` is confirm-preview** → the first call returns a preview, then `confirm=true` is required (this is a destructive infobase operation, IRREVERSIBLE — only on explicit request).
- **The extension must be deployed into the infobase** (`update_database`) before a run; after an on-disk edit of a test module → `revalidate_objects(projectName="TestConfiguration.tests", objects=["CommonModule.<TestModule>"])` → `update_database` (deploy) → `run_yaxunit_tests`. Use `clean_project` only for a whole-project rebuild — it discards unsaved model edits.
- **The EDT extension project is named `<base>.<extName>`** (e.g. `TestConfiguration.tests`) — use this name in `revalidate_objects`/`get_project_errors`/`get_module_structure`. But `filter.extensions` takes the *extension configuration* name (`tests`).
- **Expected EDT warnings** (NOT errors, the run is unaffected): `Variable 'ЮТест'/'ЮТТесты' is not defined` — the engine isn't in the EDT workspace, it resolves at runtime from the loaded `.cfe`; `common-module-type` — a BSP-style opinion about a server module's context flags, inapplicable to test modules.
- The MCP client call timeout may be shorter than the run — set a small `waitSeconds` (≈30). On `Pending`, keep the returned `jobId` and poll `get_job_status`; do not reconstruct the start arguments to address a known run. A repeated start is only a live duplicate guard, not the polling interface.
- To stop a live run, preview with `cancel_job(jobId=...)` first. Confirmed YAXUnit cancellation kills the client but does **not** roll back the infobase; the report is partial or absent. After the debug job returns a launch handle, use `terminate_launch` for the running session.

## Example in the repo

`tests/tests` — the `tests` extension (prefix `tests_`), module [tests_SampleTests](../../../tests/tests/src/CommonModules/tests_SampleTests/Module.bsl): **8 cases** (equality; a cross-config call `Calc.Add` from the extension; a call to a sibling extension module `tests_MathHelper`; subtraction; a string-assert chain; parameterized ×3). **Green run:** `run_yaxunit_tests(launchConfigurationName="TestConfiguration Thin Client", modules="tests_SampleTests")` → **8/8 PASSED**.

A separate module [tests_FailureDemo](../../../tests/tests/src/CommonModules/tests_FailureDemo/Module.bsl) (1 passing + 1 **intentionally failing**) verifies that failures are reflected correctly in the report counters. So a run **with no filter** (the whole `extensions=["tests"]`) includes that 1 expected fail (Total 10 → 9 passed, 1 failed) — that is **by design**, not a bug; for a green run filter `modules="tests_SampleTests"`. The full live round-trip e2e validation (pass/fail counters + debug suspend/resume + launch id + profiling) is `tests/e2e/tools/test_live_roundtrip.py`, gated behind `EDT_MCP_LIVE_INFOBASE=1`.

## Sources
- [YAxUnit (engine + docs)](https://bia-technologies.github.io/yaxunit/) · [repository](https://github.com/bia-technologies/yaxunit)
- [edt-test-runner (EDT plugin)](https://bia-technologies.github.io/edt-test-runner/)
