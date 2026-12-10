# Writing specs — triangulate behavior three ways

Faraday pins a behavior three independent ways before it is trusted: a **writ**
property spec (laws a prover checks), a **deftest** (clojure.test), and a
**gherkin feature** (drives the real function). A bug that slips past one leg
is caught by another. Write the spec *first* — it is the contract the
implementation must satisfy.

## Why we do it this way

- **The pure sibling is not the whole story.** Twice in this codebase a fix
  shipped silently because only the pure helper was tested while the impure
  seam that wired it in went unverified (`inherited-nofile-hard`, the
  static-egress-drop). Three legs force you to cover the wiring, not just the
  math.
- **writ is a prover, not a test.** It generates inputs and finds
  counterexamples — a `forall` law over generated values beats a handful of
  hand-picked asserts.
- **The feature drives the real caller.** writ + deftest exercise the pure
  function; the feature scenario invokes it through the real dispatch path
  (tool wiring, step defs, board state), which is where integration bugs live.
- **Spec-first means the spec constrains the fix.** If a state machine can't be
  expressed in writ, that is information: pin it with deftest + feature and say
  so.

## The three legs

| leg | file | what it proves | run by |
|---|---|---|---|
| writ | `harness/test/faraday/<name>_spec.clj` | laws over generated inputs (`forall`, `graph`) | `make check` (via `@covered-by-writ`) |
| deftest | `<module>/test/faraday/<name>_test.clj` | concrete exact-equality | `make test` (or `@covered-by-test`) |
| feature | `spec/<name>.feature` + steps in `harness/src/faraday/bdd/steps.clj` | the real caller (application path) | `make spec` |

## Quick start (the recipe)

### 1. Extract the pure logic into its own namespace

writ's `(spec ns {:require :tested})` static-checks the **whole** target
namespace. Put the pure function in its own namespace — never beside impure
code (atoms, IO, `slurp`, shell, `.charAt`, `MessageDigest`).

```clojure
(ns faraday.calculus.foo
  (:require [clojure.string :as str]))

(defn normalize [x] (str/lower-case (str x)))
```

### 2. Write the writ spec

`harness/test/faraday/foo_spec.clj`, namespace `faraday.foo-spec`:

```clojure
(ns faraday.foo-spec
  (:require [faraday.calculus.foo :as foo]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.calculus.foo {:require :tested})

(ann normalize [String -> String])

;; a refinement is the output type the graph proves the fn lands in
(refine Clean [s String] (not (str/blank? s)))

;; one graph is REQUIRED (the spec fails with "declares no state graph")
(graph normalize
  {:states {:text String :clean Clean}
   :edges  {:text {[normalize] #{:clean}}}})

;; concrete laws + forall laws
(law lowercases (= "abc" (foo/normalize "ABC")))
(law never-blank (forall [s String] (not (str/blank? (foo/normalize s)))))
```

### 3. Write the deftest

`<module>/test/faraday/foo_test.clj`, namespace `faraday.foo-test`:

```clojure
(ns faraday.foo-test
  (:require [faraday.calculus.foo :as foo]
            [clojure.test :refer [deftest is]]))

(deftest normalizes (is (= "abc" (foo/normalize "ABC"))))

(def summary (clojure.test/run-tests 'faraday.foo-test))
(when-not (zero? (+ (:fail summary) (:error summary))) (System/exit 1))
```

### 4. Write the feature + step defs

`spec/foo.feature`:

```gherkin
@covered-by faraday.calculus.foo/normalize
@covered-by-writ faraday.foo-spec
Feature: foo
    @covered-by faraday.calculus.foo/normalize
    @covered-by-writ faraday.foo-spec
  Scenario: normalize lowercases
    Given a fresh policy context
    When I normalize ABC
    Then the result is abc
```

Then add a step def to `harness/src/faraday/bdd/steps.clj` (each regex maps to a
fn; capture groups arrive as strings):

```clojure
[#"^When I normalize (.+)$"
 (fn [x] (swap! ctx assoc :result (foo/normalize x)) true)]
[#"^Then the result is (.+)$"
 (fn [want] (assert! (= want (:result @ctx)) "mismatch"))]
```

### 5. Verify

```
make spec    # the gherkin features
make check   # writ laws (@covered-by-writ) + tagged deftests (@covered-by-test)
make test    # the deftest files
git diff --stat   # confirm you only touched the files you meant to
```

## The writ rules (what will bite you)

1. **Pure namespace only.** `{:require :tested}` rejects the whole target ns if
   it contains host interop (`.charAt`, `MessageDigest`, `slurp`, `sh`), a set
   called as a function (`(open-delims c)` — use `contains?`), an index loop
   (`(recur (inc i))` — recurse on `(rest xs)` / `(subs s 1)`), `(seq ...)`
   producing a lazy seq, or atoms. Extract the pure core into its own ns.
2. **Graph input state is a typed collection, not `Any`.** A graph over `Any`
   makes the prover generate a keyword and `reduce` throws. Type it
   `(Vec Any)` (or `(List T)` / `(Map K V)`).
3. **Message-string laws need `forall`, not one example.** writ's adequacy
   checker rejects a law that pins only one input — a buggy fn that returns
   garbage for every other input still passes. Add `(forall [n Nat] ...)`
   or an exact-equality law.
4. **State machines / parsers can't be writ-checked.** A char-by-char scanner
   can't express `dec`/`rest`/`next` descent over a finite typed collection.
   Pin it with deftest + feature and say so (see `faraday.harness.scan`).
5. **`@covered-by-test` needs the test ns on the harness classpath.** That is
   `harness/test`, `core/test`, `thread/test` — **not** `agent/test`. Run agent
   tests via `make test` instead of tagging them `@covered-by-test`.

## Commands

| command | what it runs |
|---|---|
| `make spec` | gherkin features → step defs |
| `make check` | writ laws (`@covered-by-writ`) + tagged deftests (`@covered-by-test`) |
| `make test` | the hermetic deftest files (policy/mw/turn/failure/chat/recall/self/...) |
| `make ci` | kondo lint + test + spec + check — the full gate |

## Tags

- `@covered-by <ns/fn>` — the code a scenario exercises (the coverage ledger).
- `@covered-by-writ <spec-ns>` — names the writ spec `make check` must prove.
- `@covered-by-test <ns/var>` — names a clojure.test deftest `make check` runs.

See `spec/COVERAGE.md` for the feature ↔ test map.

## Skills (scoped, convention-over-configuration)

A **skill** is a drop-in `.clj` that extends the toolbelt. The convention is a
`.skills/` directory (dot-prefixed, like `.faraday/`) that can sit at any level
— a module, the project root, or a `spec/` subdir:

```
project/.skills/          # project-wide
project/module/.skills/   # per-module (shadows the project's)
spec/.skills/             # scoped to spec/
```

`resolve-skills` walks **up** the tree (like `find-root` walks up to
`.faraday/harness.db`), nearest `.skills/` first, so a module's skill shadows
the project's. Each file declares itself with `defskill` — a bundle of
`guidance` + `tools` (+ `hooks`):

```clojure
;; .skills/greet.clj
(faraday.harness.skill/defskill
  {:name "greet"
   :guidance "use greet when the operator asks for a greeting"
   :tools [{:name "greet" :desc "say hello by name"
            :args "{:name \"world\"}"
            :parameters {:type "object" :properties {:name {:type "string"}}}
            :exec (fn [args] {:status :ok :stdout (str "hi " (:name args)) :stderr ""})}]})
```

Load it with the `load_skill` tool (list loaded skills with `skills`); its
tools join `tool-specs` (so `list_tools` and the model prompt pick them up) and
run through the normal exec path. No config file, no recompile — location is
the convention. See `spec/.skills/greet.clj` for a working example.

## Feature-first triangulation (standing rule)

Every open code task must name its triangulation target — a `spec/<area>.feature` scenario plus a named test var tagged `@covered-by-test` — or explicitly declare itself pure (no observable feature seam) with a reason. A code task is not "done" until its scenario is green under `harness bdd:check`.

### Canonical recipe

1. **Write the failing scenario first.** Add `spec/<area>.feature` with a scenario describing the observable behavior. Run the check — it must FAIL (fail-before).
2. **Name the test var.** Annotate the implementing test with `@covered-by-test` so the scenario links to a concrete var (see COVERAGE.md).
3. **Add a writ law where an invariant matters.** If the behavior encodes a durable invariant, add a writ law so the scenario is guarded at the law level too.
4. **Run until green.** `cd harness && jolt run -m faraday.bdd.check` — the scenario must pass (green-after).

### Non-vacuous scenario rule

A scenario that cannot fail is hollow and must be tightened or dropped. Discipline (matching hook `add` known-bad fixture rule): verify the scenario fails against a known-bad fixture — e.g. temporarily break the implementation or point the step at a deliberately wrong value — confirm red, then restore and confirm green. A scenario that passes against a known-bad fixture is testing nothing; tighten it (sharper assertion, more specific step) or drop it.

### Definition-of-done gate

Before closing a code task: (a) its named feature scenario is green under `faraday.bdd.check`, (b) the scenario is non-vacuous (fails against a known-bad fixture), (c) the `@covered-by-test` link resolves to the named var. Pure tasks record their purity reason in the task body instead.
