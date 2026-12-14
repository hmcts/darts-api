// Standalone checks; Jenkins/GitHub are stubbed and no credentials or deployments are used.
def loader = new GroovyClassLoader(getClass().classLoader)
loader.parseClass('''
package uk.gov.hmcts.contino
class AppPipelineConfig { def vaultSecrets }
class GithubAPI {
  def steps
  GithubAPI(steps) { this.steps = steps }
  boolean checkForLabel(branch, label) { steps.labels.contains(label) }
}
''')
loader.parseClass('''
package uk.gov.hmcts.pipeline
class AgentSelector { static String labelForEnvironment(environment, env, product) { 'stg' } }
''')
loader.parseClass('''
package org.jenkinsci.plugins.workflow.steps
class FlowInterruptedException extends Exception {}
''')

String sha = 'a' * 40
String otherSha = 'b' * 40
String sourceBranch = 'dma-123-this-branch'
String portal = 'https://darts-portal-api-pr-3503.dev.platform.hmcts.net'
String api = 'https://darts-api-pr-3503.dev.platform.hmcts.net'
String lsRemote = 'GIT_TERMINAL_PROMPT=0 git ls-remote --heads https://github.com/hmcts/darts-automation-playwright.git'
int checks = 0
def pipeline = { List labels = [] ->
  def binding = new Binding([
      labels: labels, messages: [],
      env: [BRANCH_NAME: 'PR-3503', CHANGE_BRANCH: sourceBranch, CHANGE_ID: '3503', NODE_NAME: 'agent-1'],
      error: { message -> throw new IllegalArgumentException(message.toString()) },
      withEnvironmentAgent: { environment, product, body -> body() }
  ])
  binding.echo = { message -> binding.messages << message.toString() }
  new GroovyShell(loader, binding).parse(new File('bin/ci/playwright-e2e.groovy').text, 'PlaywrightE2E.groovy')
}
def rejects = { String message, Closure operation ->
  try {
    operation()
  } catch (IllegalArgumentException failure) {
    assert failure.message.contains(message): failure.message
    checks++
    return
  }
  throw new AssertionError("Expected failure containing: ${message}")
}

// Exact, case-sensitive matching works for all Git branch naming conventions, not just DMA tickets.
def selector = pipeline()
[sourceBranch, 'feature/search/refinement', 'master', 'release-2026', 'DMA-123'].each { branch ->
  assert selector.selectPlaywrightRevision(branch, "${sha}\trefs/heads/${branch}\n") == [branch: branch, sha: sha]
  checks++
}
['dma-123-not-this-branch', 'dma-123-this-branch-extra', 'dma-1230-this-branch', 'DMA-123-this-branch'].each { branch ->
  assert selector.selectPlaywrightRevision(sourceBranch, "${sha}\trefs/heads/${branch}\n") == null
  checks++
}
assert selector.selectPlaywrightRevision(sourceBranch, "${sha}\trefs/tags/${sourceBranch}\n") == null
assert selector.selectPlaywrightRevision(sourceBranch, '') == null
assert selector.selectPlaywrightRevision(sourceBranch,
    "${otherSha}\trefs/heads/dma-123-not-this-branch\n${sha}\trefs/heads/${sourceBranch}\n").sha == sha
checks += 3
[null, '', 'a' * 39, 'a' * 41, 'g' * 40, 'A' * 40].each { invalid ->
  assert !selector.validPlaywrightCommit(invalid)
  checks++
}
assert selector.validPlaywrightCommit('0123456789abcdef' * 2 + '01234567')
checks++
rejects('valid Playwright commit') { selector.selectPlaywrightRevision(sourceBranch, "invalid refs/heads/${sourceBranch}") }

// Labels select either mainline or the complete CHANGE_BRANCH; branch selection takes precedence.
[[], ['unrelated'], ['pw_e2e'], ['pw_e2e_branch'], ['pw_e2e:123'],
 ['pw_e2e_branch:123'], ['pw_e2e', 'pw_e2e_branch']].each { labels ->
  def entry = pipeline(labels)
  def calls = []
  entry.metaClass.runTests = { String environment, String portalUrl, String apiUrl, String branch ->
    calls << [environment, portalUrl, apiUrl, branch]
  }
  entry.call('stg', portal, api + '/')
  assert calls == (labels.contains('pw_e2e_branch') ? [['stg', portal, api, sourceBranch]] :
      labels.contains('pw_e2e') ? [['stg', portal, api, 'master']] : [])
  checks++
}
[null, 'feature/any-branch'].each { source ->
  def mainline = pipeline(['pw_e2e'])
  mainline.env.CHANGE_BRANCH = source
  mainline.metaClass.runTests = { String environment, String portalUrl, String apiUrl, String branch -> assert branch == 'master' }
  mainline.call('stg', portal, api)
  checks++
}
def missingSource = pipeline(['pw_e2e_branch'])
missingSource.env.CHANGE_BRANCH = null
missingSource.call('stg', portal, api)
assert missingSource.messages.any { it.startsWith('WARNING:') && it.contains('CHANGE_BRANCH') }
checks++
def fork = pipeline(['pw_e2e_branch'])
fork.env.CHANGE_FORK = 'external-contributor'
fork.env.CHANGE_ID = null
fork.call('stg', portal, api)
checks++
def entry = pipeline(['pw_e2e'])
[null, '', '0', '03503', '-1', '3503x'].each { value ->
  entry.env.CHANGE_ID = value
  rejects('requires an API pull request number') { entry.call('stg', portal, api) }
}
entry.env.CHANGE_ID = '3503'
rejects('requires the portal and API for this PR') { entry.call('stg', portal, api.replace('3503', '3504')) }
rejects('requires the portal and API for this PR') { entry.call('stg', 'https://darts.staging.apps.hmcts.net', api) }

// Changing labels must not retain the previous selection.
def switched = pipeline()
def selectedBranches = []
switched.metaClass.runTests = { String environment, String portalUrl, String apiUrl, String branch ->
  selectedBranches << branch
}
[['pw_e2e'], ['pw_e2e_branch'], ['pw_e2e'], ['pw_e2e', 'pw_e2e_branch'], []].each { labels ->
  switched.binding.setVariable('labels', labels)
  switched.call('stg', portal, api)
}
assert selectedBranches == ['master', sourceBranch, 'master', sourceBranch]
println 'PASS: label switch mainline -> exact branch -> mainline; branch precedence and no-label skip verified'
checks++

// Boundaries and the single configurable cap; skipped tests do not request workers.
[[0, 0], [1, 1], [2, 1], [8, 1], [9, 2], [16, 2], [17, 2], [120, 2]].each { example ->
  assert selector.calculateShardCount(example[0], 2, 8) == example[1]
  checks++
}
assert selector.calculateShardCount(17, 3, 8) == 3
assert selector.calculateShardCount(120, 1, 8) == 1
assert selector.playwrightSettings() == [maxShards: 2, testsPerShard: 8, workersPerShard: 4, timeoutMinutes: 15, reportSeconds: 60]
checks += 3
[[-1, 2, 8], [1, 0, 8], [1, 2, 0]].each { arguments ->
  rejects('Invalid Playwright shard settings') { selector.calculateShardCount(*arguments) }
}
assert selector.countPlaywrightTests([:]) == 0
assert selector.countPlaywrightTests([suites: [[specs: [[tests: [[expectedStatus: 'passed'], [expectedStatus: 'skipped']]]]],
    [suites: [[specs: [[tests: [[expectedStatus: 'failed'], [expectedStatus: 'passed']]]]]]]]]) == 3
assert selector.remainingReportSeconds([deadlineMillis: System.currentTimeMillis() - 120000L], [reportSeconds: 60]) == 1
checks += 3

// These mocks check orchestration contracts, not actual Jenkins scheduling/CPS behaviour.
def scenarios = [
    [name: 'mainline', tests: 16], [name: 'exact', tests: 16],
    [name: 'both-labels', tests: 16, labels: ['pw_e2e', 'pw_e2e_branch']], [name: 'small', tests: 2],
    [name: 'eight', tests: 8], [name: 'nine', tests: 9], [name: 'large', tests: 120],
    [name: 'higher-cap', tests: 17, cap: 3], [name: 'one-cap', tests: 120, cap: 1],
    [name: 'zero', tests: 0], [name: 'all-skipped', tests: 0],
    [name: 'missing', tests: 16], [name: 'missing-mainline', tests: 16], [name: 'similar-only', tests: 16],
    [name: 'mismatch', tests: 16], [name: 'remote-failure', tests: 16], [name: 'discovery-failure', tests: 16],
    [name: 'first-fail', tests: 16], [name: 'second-fail', tests: 16], [name: 'timeout', tests: 16],
    [name: 'allocation-failure', tests: 16], [name: 'second-never-starts', tests: 16], [name: 'merge-failure', tests: 16],
    [name: 'merge-timeout', tests: 16], [name: 'missing-stash', tests: 16], [name: 'same-agent', tests: 16]
]
scenarios.each { scenario ->
  String name = scenario.name
  boolean mainline = name in ['mainline', 'missing-mainline']
  String branch = mainline ? 'master' : sourceBranch
  String expectedSha = mainline ? sha : otherSha
  def runner = pipeline(scenario.labels ?: [mainline ? 'pw_e2e' : 'pw_e2e_branch'])
  if (scenario.cap) {
    runner.metaClass.playwrightSettings = { ->
      [maxShards: scenario.cap, testsPerShard: 8, workersPerShard: 4, timeoutMinutes: 15, reportSeconds: 60]
    }
  }
  int expectedShards = selector.calculateShardCount(scenario.tests, scenario.cap ?: 2, 8)
  def checkouts = []
  def shardRuns = []
  def commands = []
  def archives = []
  def stashed = []
  def unstashed = []
  def locks = []
  def values = [:]
  int nodeDepth = 0
  int nodeCount = 0
  String stageName = ''
  String summary = ''
  boolean inSecrets = false
  runner.metaClass.checkoutPlaywright = { String revision -> assert revision == expectedSha; checkouts << revision }
  def steps = [
    dir: { path, body -> body() },
    timeout: { options, body ->
      assert options.unit == 'MINUTES' ? options.time == 15 : options.time > 0 && options.time <= 60
      body()
    },
    stage: { label, body ->
      String previous = stageName
      stageName = label.toString()
      try { body() } finally { stageName = previous }
    },
    node: { label, body ->
      assert nodeDepth == 0 : 'A discovery/coordinator/shard agent was retained while requesting another'
      assert label == 'stg'
      nodeCount++
      if (name == 'allocation-failure' && stageName == 'Playwright 1/2') throw new IllegalArgumentException('Agent unavailable')
      if (name == 'second-never-starts' && stageName == 'Playwright 2/2') {
        throw loader.loadClass('org.jenkinsci.plugins.workflow.steps.FlowInterruptedException').newInstance()
      }
      if (name == 'merge-timeout' && stageName == 'Merge Playwright reports') {
        throw loader.loadClass('org.jenkinsci.plugins.workflow.steps.FlowInterruptedException').newInstance()
      }
      String previous = runner.env.NODE_NAME
      runner.env.NODE_NAME = name == 'same-agent' ? 'single-agent' : "agent-${nodeCount}".toString()
      nodeDepth++
      try { body() } finally { nodeDepth--; runner.env.NODE_NAME = previous }
    },
    lock: { options, body ->
      String resource = options.resource.toString()
      assert resource == "playwright-e2e-${runner.env.NODE_NAME}".toString()
      assert !locks.contains(resource)
      locks << resource
      try { body() } finally { locks.remove(resource) }
    },
    withEnv: { entries, body ->
      def previous = new LinkedHashMap(values)
      entries.each { value ->
        int separator = value.indexOf('=')
        values[value.substring(0, separator)] = value.substring(separator + 1)
      }
      try { body() } finally { values.clear(); values.putAll(previous) }
    },
    parallel: { branches ->
      assert nodeDepth == 0
      assert branches.size() == expectedShards
      def failures = []
      for (def body in branches.values()) {
        try { body() } catch (Exception failure) {
          if (failure.class.name.endsWith('FlowInterruptedException')) throw failure
          failures << failure
        }
      }
      if (failures) throw failures[0]
    },
    withTeamSecrets: { config, environment, product, body ->
      assert nodeDepth == 1 && !inSecrets
      assert environment == 'stg' && product == 'darts'
      def mapped = config.vaultSecrets['darts-${env}'].collectEntries { [(it.envVariable): it.name] }
      assert mapped.DARTS_ADMIN_USERNAME == 'DartsAdminUserName'
      assert mapped.AUTOMATION_TRANSCRIBER_USERNAME == 'DartsTranscriberTestUsername'
      assert mapped.AUTOMATION_EXTERNAL_PASSWORD == 'DartsExternalUsersTestPassword'
      inSecrets = true
      try { body() } finally { inSecrets = false }
    },
    deleteDir: { -> },
    readFile: { path -> assert path == 'bin/ci/run-playwright.sh'; 'existing shell runner' },
    writeFile: { options -> if (options.file == 'playwright-e2e-summary.txt') summary = options.text },
    stash: { options -> stashed << options.name.toString() },
    unstash: { stashName ->
      if (name == 'missing-stash' && stashName.toString().endsWith('-2')) throw new IllegalArgumentException('Missing stash')
      if (!stashed.contains(stashName.toString())) throw new IllegalArgumentException('Missing stash')
      unstashed << stashName.toString()
    },
    archiveArtifacts: { options -> archives << options.artifacts.toString() },
    publishHTML: { options -> },
    readJSON: { options ->
      assert options.returnPojo
      if (options.file == 'playwright-discovery.json') {
        def tests = (0..<scenario.tests).collect { [expectedStatus: 'passed'] }
        if (name == 'all-skipped') tests = [[expectedStatus: 'skipped'], [expectedStatus: 'skipped']]
        return [suites: [[specs: [[tests: tests]]]], errors: name == 'discovery-failure' ? [[message: 'Invalid test']] : []]
      }
      assert options.file == 'report-results.json'
      return [stats: [expected: scenario.tests, unexpected: 0, flaky: 0], errors: []]
    },
    sh: { options ->
      if (options instanceof Map) {
        commands << options.script
        if (options.script == lsRemote) {
          assert nodeDepth == 0
          if (name == 'remote-failure') throw new IllegalArgumentException('Git remote unavailable')
          if (name == 'missing') return "${sha}\trefs/heads/master\n"
          if (name == 'missing-mainline') return "${otherSha}\trefs/heads/${sourceBranch}\n"
          if (name == 'similar-only') return "${otherSha}\trefs/heads/dma-123-not-this-branch\n"
          return "${sha}\trefs/heads/master\n${otherSha}\trefs/heads/${sourceBranch}\n"
        }
        assert options.script == 'git rev-parse HEAD'
        return name == 'mismatch' ? sha : expectedSha
      }
      String command = options.toString()
      commands << command
      assert nodeDepth == 1
      if (command.endsWith(' setup') || command.endsWith(' discover') || command.endsWith(' prepare')) assert !inSecrets
      if (command.endsWith(' test')) {
        assert inSecrets
        assert values.PW_SHARD_TOTAL == expectedShards.toString() && values.PW_WORKERS == '4'
        assert values.DARTS_PORTAL == portal && values.DARTS_API == api
        String index = values.PW_SHARD_INDEX
        shardRuns << index
        if (name == 'timeout') throw loader.loadClass('org.jenkinsci.plugins.workflow.steps.FlowInterruptedException').newInstance()
        if ((name == 'first-fail' && index == '1') || (name == 'second-fail' && index == '2')) {
          throw new IllegalArgumentException('Test failure')
        }
      }
      if (command.endsWith(' merge') && (name == 'merge-failure' || unstashed.size() != expectedShards)) {
        throw new IllegalArgumentException('Incomplete or failed merged report')
      }
      null
    }
  ]
  steps.each { key, implementation -> runner.binding.setVariable(key, implementation) }
  Throwable failure = null
  try { runner.call('stg', portal, api) } catch (Throwable caught) { failure = caught }
  assert nodeDepth == 0 && locks.empty : name
  if (name in ['missing', 'missing-mainline', 'similar-only']) {
    assert !failure : failure
    assert checkouts.empty && shardRuns.empty && archives.empty
    assert runner.messages.any { it.startsWith('WARNING:') && it.contains(branch) && it.contains('build will continue') }
  } else {
    assert archives.contains('playwright-e2e-summary.txt') : "${name}: ${failure}; archives=${archives}"
    boolean shouldFail = name in ['mismatch', 'remote-failure', 'discovery-failure', 'first-fail', 'second-fail',
        'timeout', 'allocation-failure', 'second-never-starts', 'merge-failure', 'merge-timeout', 'missing-stash']
    assert (failure != null) == shouldFail : "${name}: ${failure}"
    if (name in ['zero', 'all-skipped']) {
      assert shardRuns.empty && checkouts.size() == 1
      assert summary.contains('SKIPPED')
    } else if (!shouldFail) {
      assert checkouts.size() == expectedShards + 2
      assert checkouts.every { it == expectedSha }
      assert summary.contains("Branch: ${branch}") && summary.contains("Commit: ${expectedSha}")
      if (name in ['mainline', 'exact', 'both-labels']) {
        println "PASS: ${runner.labels} selected '${branch}'; discovery, every shard and reporting used its commit"
      }
      assert shardRuns == (1..expectedShards).collect { it.toString() }
      assert stashed.size() == expectedShards && unstashed.size() == expectedShards
      assert summary.contains('PASSED') && summary.contains("Shards: ${expectedShards}")
    }
    if (name == 'timeout') {
      assert summary.contains('INTERRUPTED') && summary.contains('15-minute limit')
    }
    if (name == 'second-never-starts') {
      assert shardRuns == ['1']
      assert stashed == ['playwright-e2e-shard-1']
      assert summary.startsWith('Playwright E2E: INTERRUPTED')
      assert summary.contains('Shard 1: PASSED')
      assert summary.contains('Shard 2: QUEUED; agent=not allocated')
      assert summary.contains('incomplete')
      println 'PASS: shard 2 never started; run interrupted, shard 1 results retained, incomplete summary archived'
    }
    if (name in ['merge-timeout', 'merge-failure', 'missing-stash']) assert summary.contains('incomplete')
  }
  assert commands.count { it == lsRemote } == 1
  checks++
}
// A real thread pool plus a bounded fake agent pool exercises queueing without a Jenkins server.
// Latches control completion, so the simulation does not depend on sleeps or machine speed.
[[tests: 200, cap: 2, agents: 1], [tests: 200, cap: 3, agents: 2]].each { example ->
  def settings = selector.playwrightSettings()
  assert settings.maxShards == 2 // The three-shard example is a future-cap simulation only.
  settings.maxShards = example.cap
  int shardCount = selector.calculateShardCount(example.tests, settings.maxShards, settings.testsPerShard)
  assert shardCount == example.agents + 1
  def execution = [commit: sha, shardCount: shardCount, shards: [:],
      deadlineMillis: System.currentTimeMillis() + settings.timeoutMinutes * 60000L]
  def available = new java.util.concurrent.LinkedBlockingQueue<String>()
  (1..example.agents).each { available.add("simulated-agent-${it}".toString()) }
  def events = Collections.synchronizedList([])
  def assigned = new java.util.concurrent.ConcurrentHashMap<String, String>()
  def active = new java.util.concurrent.atomic.AtomicInteger(0)
  def requested = (1..shardCount).collect { new java.util.concurrent.CountDownLatch(1) }
  def started = (1..shardCount).collect { new java.util.concurrent.CountDownLatch(1) }
  def finish = (1..shardCount).collect { new java.util.concurrent.CountDownLatch(1) }
  def executor = java.util.concurrent.Executors.newFixedThreadPool(shardCount)
  def branches = []
  for (int position = 0; position < shardCount; position++) {
    int slot = position
    String index = (slot + 1).toString()
    execution.shards[index] = [result: 'QUEUED', phase: 'Waiting for agent']
    def branch = pipeline()
    branch.metaClass.preparePlaywright = { String revision, String shellRunner -> assert revision == sha }
    branch.metaClass.executeShard = { String actualIndex, int total, int workers, String environment,
                                     String portalUrl, String apiUrl, String shellRunner ->
      assert actualIndex == index && total == shardCount && workers == 4
      assigned[index] = branch.env.NODE_NAME
      assert active.incrementAndGet() <= example.agents
      events.add("Shard ${index} started on ${branch.env.NODE_NAME}".toString())
      started[slot].countDown()
      try {
        assert finish[slot].await(5, java.util.concurrent.TimeUnit.SECONDS) : 'Simulation completion signal missing'
      } finally {
        active.decrementAndGet()
      }
      events.add("Shard ${index} finished".toString())
    }
    [node: { label, body ->
       assert label == 'stg'
       events.add("Shard ${index} requested an agent".toString())
       requested[slot].countDown()
       String agent = available.poll(5, java.util.concurrent.TimeUnit.SECONDS)
       assert agent : 'Simulation agent allocation timed out'
       branch.env.NODE_NAME = agent
       try { body() } finally {
         events.add("Shard ${index} released ${agent}".toString())
         available.put(agent)
       }
     },
     lock: { options, body -> body() }, withEnv: { variables, body -> body() },
     dir: { directory, body -> body() }, stage: { label, body -> body() },
     timeout: { options, body -> body() }, deleteDir: { -> },
     stash: { options -> }, archiveArtifacts: { options -> }].each { step, body -> branch.binding.setVariable(step, body) }
    branches << branch
  }
  def futures = []
  try {
    for (int position = 0; position < example.agents; position++) {
      int slot = position
      futures << executor.submit({ ->
        branches[slot].runDistributedShard((slot + 1).toString(), settings, execution, 'stg', portal, api, 'shell runner')
        return null
      } as java.util.concurrent.Callable)
    }
    for (int position = 0; position < example.agents; position++) {
      assert started[position].await(5, java.util.concurrent.TimeUnit.SECONDS)
    }
    assert active.get() == example.agents && available.empty
    int queued = example.agents
    futures << executor.submit({ ->
      branches[queued].runDistributedShard((queued + 1).toString(), settings, execution, 'stg', portal, api, 'shell runner')
      return null
    } as java.util.concurrent.Callable)
    assert requested[queued].await(5, java.util.concurrent.TimeUnit.SECONDS)
    assert started[queued].count == 1 : 'A shard started without an available agent'
    finish[0].countDown()
    assert started[queued].await(5, java.util.concurrent.TimeUnit.SECONDS)
    assert assigned[(queued + 1).toString()] == assigned['1'] : 'The freed agent was not reused'
    if (example.agents == 2) {
      assert execution.shards['2'].result == 'RUNNING' : 'The queued shard waited for every running shard to finish'
    }
    finish.each { it.countDown() }
    futures.each { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
    assert execution.shards.values().every { it.result == 'PASSED' }
    assert active.get() == 0 && available.size() == example.agents
    println "Simulation: ${example.tests} tests, ${shardCount} shards, ${example.agents} available agent(s)"
    events.each { println "  ${it}" }
    checks++
  } finally {
    finish.each { it.countDown() }
    executor.shutdownNow()
    executor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
  }
}
println "Passed ${checks} Playwright pipeline contract and simulation checks"
