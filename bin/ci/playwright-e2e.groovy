import uk.gov.hmcts.contino.AppPipelineConfig
import uk.gov.hmcts.contino.GithubAPI
import uk.gov.hmcts.pipeline.AgentSelector

def call(String environment, String portalUrl, String apiUrl) {
  String pullRequest = env.CHANGE_ID
  if (!pullRequest || env.BRANCH_NAME != "PR-${pullRequest}") {
    echo 'Skipping Playwright E2E: only API PR environments are supported'
    return
  }
  if (env.CHANGE_FORK) {
    echo 'Skipping Playwright E2E for a fork pull request'
    return
  }
  def githubApi = new GithubAPI(this)
  boolean selectSourceBranch = githubApi.checkForLabel(env.BRANCH_NAME, 'pw_e2e_branch')
  boolean selectMainline = githubApi.checkForLabel(env.BRANCH_NAME, 'pw_e2e')
  if (!selectSourceBranch && !selectMainline) {
    echo 'No Playwright E2E label: skipping checkout and tests'
    return
  }
  if (pullRequest.startsWith('0') || !pullRequest.every { '0123456789'.contains(it.toString()) }) {
    error('Playwright data setup requires an API pull request number')
  }
  String expectedPortal = "https://darts-portal-api-pr-${env.CHANGE_ID}.dev.platform.hmcts.net"
  String expectedApi = "https://darts-api-pr-${env.CHANGE_ID}.dev.platform.hmcts.net"
  String normalisedApi = apiUrl?.endsWith('/') ? apiUrl.substring(0, apiUrl.length() - 1) : apiUrl
  if (portalUrl != expectedPortal || normalisedApi != expectedApi) {
    error('Playwright requires the portal and API for this PR; enable_keep_helm and enable_darts_portal are required')
  }
  if (selectSourceBranch && selectMainline) {
    echo 'Both pw_e2e and pw_e2e_branch are present; pw_e2e_branch takes precedence and selects the exact API source branch'
  }
  // CHANGE_BRANCH is the API source branch; BRANCH_NAME is the Jenkins PR job name.
  String playwrightBranch = selectSourceBranch ? env.CHANGE_BRANCH : 'master'
  if (!playwrightBranch) {
    echo 'WARNING: Playwright E2E skipped because the API source branch name is unavailable (CHANGE_BRANCH)'
    return
  }

  runTests(environment, portalUrl, expectedApi, playwrightBranch)
}

boolean validPlaywrightCommit(String sha) {
  return sha != null && sha.length() == 40 && sha.every { '0123456789abcdef'.contains(it.toString()) }
}

Map selectPlaywrightRevision(String branch, String remoteHeads) {
  String expectedRef = "refs/heads/${branch}"
  def fields = remoteHeads.readLines().collect { it.tokenize() }.find {
    it.size() == 2 && it[1] == expectedRef
  }
  if (!fields) {
    return null
  }
  String sha = fields[0]
  if (!validPlaywrightCommit(sha)) {
    error('Could not resolve a valid Playwright commit from the remote branch')
  }
  return [branch: branch, sha: sha]
}

def checkoutPlaywright(String revision) {
  checkout(changelog: false, poll: false, scm: [$class: 'GitSCM', branches: [[name: revision]],
            userRemoteConfigs: [[url: 'https://github.com/hmcts/darts-automation-playwright.git']]])
}

def executeShard(String index, int total, int workers, String environment, String portalUrl, String apiUrl, String runner) {
  echo "Playwright shard ${index}/${total} on agent ${env.NODE_NAME}; ${workers} workers"
  writeFile file: '.jenkins-run-playwright.sh', text: runner
  withEnv(["DARTS_PORTAL=${portalUrl}", "DARTS_API=${apiUrl}", 'E2E_LOGIN_ROUTE=external',
           'CI=true', "PW_SHARD_TOTAL=${total}", "PW_SHARD_INDEX=${index}", "PW_WORKERS=${workers}"]) {
    sh 'bash .jenkins-run-playwright.sh setup'
    def config = new AppPipelineConfig()
    config.vaultSecrets = ['darts-${env}': [
        [secretType: 'Secret', name: 'AutomationTestUserName', version: '', envVariable: 'AUTOMATION_USERNAME'],
        [secretType: 'Secret', name: 'AutomationTestPassword', version: '', envVariable: 'AUTOMATION_PASSWORD'],
        [secretType: 'Secret', name: 'DartsAdminUserName', version: '', envVariable: 'DARTS_ADMIN_USERNAME'],
        [secretType: 'Secret', name: 'DartsTranscriberTestUsername', version: '', envVariable: 'AUTOMATION_TRANSCRIBER_USERNAME'],
        [secretType: 'Secret', name: 'DartsExternalUsersTestPassword', version: '', envVariable: 'AUTOMATION_EXTERNAL_PASSWORD'],
        [secretType: 'Secret', name: 'AzureAdB2CFuncTestROPCClientId', version: '', envVariable: 'AAD_B2C_ROPC_CLIENT_ID'],
        [secretType: 'Secret', name: 'AzureAdB2CFuncTestROPCClientSecret', version: '', envVariable: 'AAD_B2C_ROPC_CLIENT_SECRET'],
        [secretType: 'Secret', name: 'AzureAdB2CFuncTestROPCGlobalUsername', version: '', envVariable: 'AZURE_AD_FUNCTIONAL_TEST_GLOBAL_USERNAME'],
        [secretType: 'Secret', name: 'AzureAdB2CFuncTestROPCGlobalPassword', version: '', envVariable: 'AZURE_AD_FUNCTIONAL_TEST_GLOBAL_PASSWORD'],
        [secretType: 'Secret', name: 'DartsInboundStorageSasUrl', version: '', envVariable: 'E2E_AUDIO_INBOUND_SAS_URL']
    ]]
    withTeamSecrets(config, environment, 'darts') {
      sh 'bash .jenkins-run-playwright.sh test'
    }
  }
}

// Change the cap here; shard creation, result collection and merging use the calculated count.
Map playwrightSettings() {
  return [maxShards: 2, testsPerShard: 8, workersPerShard: 4, timeoutMinutes: 15, reportSeconds: 60]
}

int calculateShardCount(int testCount, int maxShards, int testsPerShard) {
  if (testCount < 0 || maxShards < 1 || testsPerShard < 1) {
    error('Invalid Playwright shard settings or test count')
  }
  if (testCount == 0) {
    return 0
  }
  return Math.min(maxShards, (testCount - 1).intdiv(testsPerShard) + 1)
}

int countPlaywrightTests(Map suite) {
  int total = 0
  for (def spec in (suite.specs ?: [])) {
    for (def test in (spec.tests ?: [])) {
      if (test.expectedStatus != 'skipped') {
        total++
      }
    }
  }
  for (def child in (suite.suites ?: [])) {
    total += countPlaywrightTests(child)
  }
  return total
}

int remainingReportSeconds(Map execution, Map settings) {
  long remaining = execution.deadlineMillis + settings.reportSeconds * 1000L - System.currentTimeMillis()
  return (int) Math.max(1L, Math.min(settings.reportSeconds as long, remaining.intdiv(1000L)))
}

def onPlaywrightAgent(String environment, String directory, Closure body) {
  String label = AgentSelector.labelForEnvironment(environment, env, 'darts')
  node(label) {
    // Multiple executors on one node must not run multiple browser shards at once.
    lock(resource: "playwright-e2e-${env.NODE_NAME}") {
      withEnv(["BUILD_AGENT_TYPE=${label}", "DEPLOYMENT_ENVIRONMENT=${environment}",
               'BUILD_AGENT_CONTAINER=', 'IS_DOCKER_BUILD_AGENT=false']) {
        dir(directory) {
          deleteDir()
          try {
            body()
          } finally {
            deleteDir()
          }
        }
      }
    }
  }
}

def preparePlaywright(String sha, String runner) {
  checkoutPlaywright(sha)
  if (sh(script: 'git rev-parse HEAD', returnStdout: true).trim() != sha) {
    error('Checked-out Playwright commit differs from the selected branch revision')
  }
  writeFile file: '.jenkins-run-playwright.sh', text: runner
}

def runDistributedShard(String index, Map settings, Map execution, String environment,
                        String portalUrl, String apiUrl, String runner) {
  Map status = execution.shards[index]
  stage("Playwright ${index}/${execution.shardCount}") {
    onPlaywrightAgent(environment, "build/playwright-e2e-shard-${index}") {
      status.agent = env.NODE_NAME
      status.phase = 'Checkout and setup'
      status.result = 'RUNNING'
      try {
        preparePlaywright(execution.commit, runner)
        status.phase = 'Setup and tests'
        executeShard(index, execution.shardCount, settings.workersPerShard, environment, portalUrl, apiUrl, runner)
        status.result = 'PASSED'
      } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException interrupted) {
        status.result = 'INTERRUPTED'
        throw interrupted
      } catch (Exception failure) {
        status.result = 'FAILED'
        throw failure
      } finally {
        // Keep each completed shard's artifacts before its workspace/agent is released.
        try {
          timeout(time: remainingReportSeconds(execution, settings), unit: 'SECONDS') {
            stash name: "playwright-e2e-shard-${index}",
                  includes: "shard-${index}/blob-report/*.zip,shard-${index}/test-results/**", allowEmpty: true
            archiveArtifacts artifacts: "shard-${index}/blob-report/*.zip,shard-${index}/test-results/**", allowEmptyArchive: true
          }
        } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException interrupted) {
          status.diagnostics = 'Artifact collection interrupted'
          throw interrupted
        } catch (Exception collectionFailure) {
          status.diagnostics = 'Could not collect shard artifacts'
          echo "WARNING: Could not collect artifacts for Playwright shard ${index}"
        }
      }
    }
  }
}

def mergePlaywrightReports(Map execution, String environment, String runner) {
  stage('Merge Playwright reports') {
    onPlaywrightAgent(environment, 'build/playwright-e2e-report') {
      try {
        // A fresh Jenkins Git checkout clears its destination; restore artifacts only after setup.
        preparePlaywright(execution.commit, runner)
        sh 'bash .jenkins-run-playwright.sh prepare'
        for (int index = 1; index <= execution.shardCount; index++) {
          try {
            unstash "playwright-e2e-shard-${index}"
          } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException interrupted) {
            throw interrupted
          } catch (Exception missingStash) {
            echo "WARNING: No artifacts available for Playwright shard ${index}; report may be incomplete"
          }
        }
        withEnv(["PW_SHARD_TOTAL=${execution.shardCount}"]) {
          sh 'bash .jenkins-run-playwright.sh merge'
        }
        def results = readJSON(file: 'report-results.json', returnPojo: true)
        def stats = results.stats
        if (stats.expected + stats.unexpected + stats.flaky == 0 || stats.unexpected > 0 || results.errors) {
          error('Playwright merged results contain failures or no executed tests')
        }
      } finally {
        archiveArtifacts artifacts: 'playwright-report/**,report-results.json,shard-*/blob-report/*.zip,shard-*/test-results/**',
                         allowEmptyArchive: true
        publishHTML target: [allowMissing: true, alwaysLinkToLastBuild: true, keepAll: true,
                             reportDir: 'playwright-report', reportFiles: 'index.html', reportName: 'Playwright E2E']
      }
    }
  }
}

def publishPlaywrightSummary(Map execution, Map settings) {
  String summary = "Playwright E2E: ${execution.result}\n" +
      "Branch: ${execution.branch}\nCommit: ${execution.commit}\n" +
      "Selected tests: ${execution.testCount}\nShards: ${execution.shardCount}\n" +
      "Workers per shard: ${settings.workersPerShard}\nExecution limit: ${settings.timeoutMinutes} minutes\n" +
      "Detail: ${execution.detail}\n"
  for (def shard in execution.shards) {
    summary += "Shard ${shard.key}: ${shard.value.result}; agent=${shard.value.agent ?: 'not allocated'}; " +
        "phase=${shard.value.phase}; diagnostics=${shard.value.diagnostics ?: 'see available artifacts'}\n"
  }
  dir('build/playwright-e2e-summary') {
    writeFile file: 'playwright-e2e-summary.txt', text: summary
    archiveArtifacts artifacts: 'playwright-e2e-summary.txt'
  }
  echo summary
}

def runTests(String environment, String portalUrl, String apiUrl, String playwrightBranch) {
  Map settings = playwrightSettings()
  Map execution = [branch: playwrightBranch, commit: null, testCount: 0, shardCount: 0,
                   result: 'STARTING', detail: 'Resolving branch', shards: [:],
                   deadlineMillis: System.currentTimeMillis() + settings.timeoutMinutes * 60000L]
  String runner = readFile('bin/ci/run-playwright.sh')
  def executionFailure = null
  try {
    timeout(time: settings.timeoutMinutes, unit: 'MINUTES') {
      stage('Resolve Playwright revision') {
        String remoteHeads = sh(
            script: 'GIT_TERMINAL_PROMPT=0 git ls-remote --heads https://github.com/hmcts/darts-automation-playwright.git',
            returnStdout: true)
        Map revision = selectPlaywrightRevision(playwrightBranch, remoteHeads)
        if (revision) {
          execution.commit = revision.sha
          echo "Playwright branch: ${playwrightBranch}; commit: ${revision.sha}; portal: ${portalUrl}; API: ${apiUrl}"
        }
      }
      if (!execution.commit) {
        execution.result = 'SKIPPED'
        echo "WARNING: Playwright E2E skipped: branch '${playwrightBranch}' does not exist in darts-automation-playwright. " +
             'The API build will continue; no fallback branch was used.'
        return
      }
      execution.detail = 'Discovering tests'
      stage('Discover Playwright tests') {
        // Release discovery capacity before queuing any shard agents.
        onPlaywrightAgent(environment, 'build/playwright-e2e-discovery') {
          preparePlaywright(execution.commit, runner)
          withEnv(["DARTS_PORTAL=${portalUrl}", "DARTS_API=${apiUrl}", 'E2E_LOGIN_ROUTE=external', 'CI=true']) {
            sh 'bash .jenkins-run-playwright.sh discover'
          }
          def discovered = readJSON(file: 'playwright-discovery.json', returnPojo: true)
          if (discovered.errors) {
            error('Playwright test discovery failed; inspect discovery logs')
          }
          execution.testCount = countPlaywrightTests(discovered)
          archiveArtifacts artifacts: 'playwright-discovery.json'
        }
      }
      execution.shardCount = calculateShardCount(execution.testCount, settings.maxShards, settings.testsPerShard)
      if (execution.shardCount == 0) {
        execution.result = 'SKIPPED'
        execution.detail = 'No runnable tests discovered'
        echo 'WARNING: No runnable Playwright tests discovered; skipping E2E'
        return
      }
      echo "Playwright: ${execution.testCount} tests, ${execution.shardCount} shard(s), ${settings.workersPerShard} workers per shard"
      def shards = [:]
      for (int index = 1; index <= execution.shardCount; index++) {
        String shardIndex = index.toString()
        execution.shards[shardIndex] = [result: 'QUEUED', phase: 'Waiting for agent']
        shards["Shard ${shardIndex}/${execution.shardCount}"] = {
          runDistributedShard(shardIndex, settings, execution, environment, portalUrl, apiUrl, runner)
        }
      }
      execution.detail = 'Running shards'
      parallel shards
      execution.result = 'PASSED'
      execution.detail = 'All shards passed'
    }
  } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException interrupted) {
    execution.result = 'INTERRUPTED'
    execution.detail = "Execution interrupted: ${settings.timeoutMinutes}-minute limit reached or build cancelled"
    executionFailure = interrupted
  } catch (Exception failure) {
    execution.result = 'FAILED'
    executionFailure = failure
  } finally {
    if (execution.shardCount > 0) {
      try {
        timeout(time: remainingReportSeconds(execution, settings), unit: 'SECONDS') {
          mergePlaywrightReports(execution, environment, runner)
        }
      } catch (Exception reportFailure) {
        execution.detail += '; merged report unavailable or incomplete; inspect shard artifacts and console logs'
        if (!executionFailure) {
          execution.result = 'FAILED'
          executionFailure = reportFailure
        }
      }
    }
    if (execution.commit || executionFailure) {
      publishPlaywrightSummary(execution, settings)
    }
  }
  if (executionFailure) {
    throw executionFailure
  }
}

return this
