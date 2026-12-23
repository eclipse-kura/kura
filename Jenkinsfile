def boolean onlyDocumentationFilesChangedIn(String workDirectory) {
    if (!env.CHANGE_TARGET) {
        echo "CHANGE_TARGET not set. Skipping check"
        return false
    }

    def changedFiles = sh(script: "cd ${workDirectory} && git diff --name-only origin/${env.CHANGE_TARGET} origin/${env.BRANCH_NAME}", returnStdout: true).trim().split("\n")

    echo "Changed files: ${changedFiles}" // Debug

    return changedFiles && changedFiles.every { it.endsWith(".md") || it.endsWith(".txt") }
}

node {
    properties([
        disableConcurrentBuilds(abortPrevious: true),
        buildDiscarder(logRotator(artifactDaysToKeepStr: '', artifactNumToKeepStr: '1', daysToKeepStr: '', numToKeepStr: '3')),
        gitLabConnection('gitlab.eclipse.org'),
        [$class: 'RebuildSettings', autoRebuild: false, rebuildDisabled: false],
        [$class: 'JobLocalConfiguration', changeReasonComment: '']
    ])

    deleteDir()

    def scmVars

    stage('Preparation') {
        dir("kura") {
            scmVars = checkout scm
        }
    }

    // Skip build if only documentation files (i.e. *.md and *.txt) have changed
    if (onlyDocumentationFilesChangedIn("kura")) {
        echo "Skipping build for documentation changes"
        currentBuild.result = 'SUCCESS'
        return
    }

    stage('Build') {
        timeout(time: 2, unit: 'HOURS') {
            dir("kura") {
                withMaven(jdk: 'adoptopenjdk-hotspot-jdk8-latest', maven: 'apache-maven-3.9.6', publisherStrategy: 'EXPLICIT') {
                    sh "touch /tmp/isJenkins.txt"
                    sh "mvn -B -f target-platform/pom.xml clean install -Pno-mirror -Pcheck-exists-plugin"
                    sh "mvn -B -f kura/pom.xml clean install -Pcheck-exists-plugin"
                    sh "mvn -B -f kura/distrib/pom.xml clean install -DbuildAll"
                    sh "mvn -B -f kura/examples/pom.xml clean install -Pcheck-exists-plugin"
                }
            }
        }
    }

    stage('Generate PMD report') {
        timeout(time: 2, unit: 'HOURS') {
            dir("kura") {
                withMaven(jdk: 'adoptopenjdk-hotspot-jdk8-latest', maven: 'apache-maven-3.9.6', publisherStrategy: 'EXPLICIT') {
                    sh "mvn -B -f kura/pom.xml pmd:aggregate-pmd-check@en50716"
                    sh "mvn -B -f kura/pom.xml pmd:aggregate-pmd-no-fork@test-annotations"
                }

                archiveArtifacts artifacts: 'kura/target/pmd.xml,kura/target/pmd-tests/pmd.xml', allowEmptyArchive: false
            }
        }
    }

    stage('Generate test reports') {
        dir("kura") {
            junit 'kura/test/*/target/surefire-reports/*.xml,kura/examples/test/*/target/surefire-reports/*.xml'
        }
    }

    stage('Generate Allure report') {
        timeout(time: 30, unit: 'MINUTES') {
            dir("kura") {
                def kuraVersion = readProperties(file: 'kura/distrib/config/kura.build.properties')['kura.version']

                // "Environment" box of the report: the rows without a value are skipped
                def environment = [
                    'Kura version': kuraVersion,
                    'Pull request': env.CHANGE_URL,
                    'Branch': env.CHANGE_BRANCH ?: env.BRANCH_NAME,
                    'Target branch': env.CHANGE_TARGET,
                    'Built commit': scmVars.GIT_COMMIT,
                    'Jenkins node': env.NODE_NAME,
                    'Jenkins node labels': env.NODE_LABELS,
                    'Jenkins executor': env.EXECUTOR_NUMBER
                ]
                // in a .properties file the spaces in the keys must be escaped
                def environmentRows = environment.findAll { it.value }.collect { "${it.key.replace(' ', '\\ ')}=${it.value}" }
                writeFile file: 'kura/target/allure/run-info/environment.properties', text: environmentRows.join('\n'), encoding: 'UTF-8'

                // "Executors" box and title of the report
                // toString(): writeJSON may not write a GString as a plain string
                writeJSON file: 'kura/target/allure/run-info/executor.json', json: [
                    name: 'Jenkins',
                    type: 'jenkins',
                    buildOrder: currentBuild.number,
                    buildName: currentBuild.fullDisplayName,
                    buildUrl: env.BUILD_URL,
                    reportName: "Eclipse Kura ${kuraVersion} - Build #${env.BUILD_NUMBER}".toString()
                ]

                withMaven(jdk: 'adoptopenjdk-hotspot-jdk8-latest', maven: 'apache-maven-3.9.6', publisherStrategy: 'EXPLICIT') {
                    // Maven is used only to download the Allure CLI, which generates the report
                    sh "mvn -B org.apache.maven.plugins:maven-dependency-plugin:3.6.1:unpack -Dartifact=io.qameta.allure:allure-commandline:2.46.2:zip -DoutputDirectory=kura/target/allure"
                    sh "bash kura/target/allure/allure-2.46.2/bin/allure generate --clean --single-file --output kura/target/allure/allure-report kura/target/allure/run-info kura/test/*/target/allure-results"
                }

                archiveArtifacts artifacts: 'kura/target/allure/allure-report/index.html', allowEmptyArchive: false
            }
        }
    }

    stage('Generate coverage report') {
        timeout(time: 30, unit: 'MINUTES') {
            // read the script from the trusted revision: the build fails if an untrusted PR modifies it
            def coverageScript = readTrusted '.jenkins/generate-coverage-report.sh'

            dir("kura") {
                writeFile file: 'kura/target/coverage/generate-coverage-report.sh', text: coverageScript

                withMaven(jdk: 'adoptopenjdk-hotspot-jdk8-latest', maven: 'apache-maven-3.9.6', publisherStrategy: 'EXPLICIT') {
                    // keep the CLI version aligned with jacoco.version in kura/pom.xml
                    sh "mvn -B org.apache.maven.plugins:maven-dependency-plugin:3.6.1:copy -Dartifact=org.jacoco:org.jacoco.cli:0.8.8:jar:nodeps -Dmdep.stripVersion=true -DoutputDirectory=kura/target/coverage"
                    sh "bash kura/target/coverage/generate-coverage-report.sh"
                }

                zip zipFile: 'kura/target/coverage/coverage-report.zip', dir: 'kura/target/coverage/report'
                archiveArtifacts artifacts: 'kura/target/coverage/coverage-report.zip', allowEmptyArchive: false
            }
        }
    }

    stage('Archive .deb artifacts') {
        dir("kura") {
            archiveArtifacts artifacts: 'kura/distrib/target/*generic*.deb', onlyIfSuccessful: true
        }
    }

    stage('Sonar') {
        timeout(time: 2, unit: 'HOURS') {
            dir("kura") {
                withMaven(jdk: 'temurin-jdk17-latest', maven: 'apache-maven-3.9.6') {
                    withCredentials([string(credentialsId: 'sonarcloud-token', variable: 'SONARCLOUD_TOKEN')]) {
                        withSonarQubeEnv {
                            sh '''
                                mvn -B -f kura/pom.xml org.sonarsource.scanner.maven:sonar-maven-plugin:5.5.0.6356:sonar \
                                    -Dmaven.test.failure.ignore=true \
                                    -Dsonar.organization=eclipse \
                                    -Dsonar.host.url=${SONAR_HOST_URL} \
                                    -Dsonar.token=${SONARCLOUD_TOKEN} \
                                    -Dsonar.branch.name=${BRANCH_NAME} \
                                    -Dsonar.branch.target=${CHANGE_TARGET} \
                                    -Dsonar.java.source=8 \
                                    -Dsonar.java.binaries='target/classes' \
                                    -Dsonar.core.codeCoveragePlugin=jacoco \
                                    -Dsonar.java.pmd.reportPaths=target/pmd.xml,target/pmd-tests/pmd.xml \
                                    -Dsonar.projectKey=org.eclipse.kura:kura \
                                    -Dsonar.exclusions=test-util/**/*.java,emulator/**/*.java,org.eclipse.kura.web2/**/*.java,org.eclipse.kura.nm/src/main/java/org/freedesktop/**/*,org.eclipse.kura.nm/src/main/java/fi/w1/**/*,org.eclipse.kura.linux.gpio.libgpiod/src/main/java/org/eclipse/kura/linux/gpio/libgpiod1/LibGpiodV1Native.java,org.eclipse.kura.linux.gpio.libgpiod/src/main/java/org/eclipse/kura/linux/gpio/libgpiod2/LibGpiodV2Native.java \
                                    -Dsonar.test.exclusions=test-util/**/*,emulator/**/*,examples/**/* \
                                    -Dsonar.coverage.exclusions=test/**/* \
                                    -Dsonar.cpd.exclusions=test/**/* \
                                    -Dsonar.issue.ignore.multicriteria=tests \
                                    -Dsonar.issue.ignore.multicriteria.tests.ruleKey=* \
                                    -Dsonar.issue.ignore.multicriteria.tests.resourceKey=test/**/*
                            '''
                        }
                    }
                }
            }
        }
    }

    stage('quality-gate') {
        // Sonar quality gate
        timeout(time: 30, unit: 'MINUTES') {
            withCredentials([string(credentialsId: 'sonarcloud-token', variable: 'SONARCLOUD_TOKEN')]) {
                def qg = waitForQualityGate()
                if (qg.status != 'OK') {
                    error "Pipeline aborted due to sonar quality gate failure: ${qg.status}"
                }
            }
        }
    }
}
