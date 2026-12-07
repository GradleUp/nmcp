package nmcp.internal

import gratatouille.GExtension
import gratatouille.capitalizeFirstLetter
import nmcp.CentralPortalOptions
import nmcp.NmcpAggregationExtension
import nmcp.LocalRepositoryOptions
import nmcp.internal.task.registerNmcpPublishFileByFileToFileSystemTask
import nmcp.nmcpAggregationExtensionName
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.artifacts.result.ArtifactResult
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.attributes.Usage
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider

@GExtension(
    pluginId = "com.gradleup.nmcp.aggregation",
    publicType = NmcpAggregationExtension::class,
    extensionName = nmcpAggregationExtensionName,
)
internal abstract class DefaultNmcpAggregationExtension(private val project: Project) : NmcpAggregationExtension {
    private val spec = project.objects.newInstance(CentralPortalOptions::class.java)

    internal val consumerConfiguration = project.configurations.register(nmcpConsumerConfigurationName) {
        it.isCanBeResolved = true
        it.isCanBeConsumed = false

        it.configureAttributes(project)
    }

    override val allFiles: ConfigurableFileCollection = project.files()

    private val zipProvider: Provider<RegularFile>

    init {
        allFiles.from(
            consumerConfiguration
                .map {
                    /**
                     * Check for duplicate project names lazily, when the aggregation is resolved, rather than at configuration time.
                     * This way, it doesn't break IDE sync.
                     * See https://github.com/GradleUp/nmcp/issues/281
                     */
                    checkDuplicateProjectNames()
                    it.incoming
                    .artifactView {
                        it.lenient(lenient.getOrElse(false))
                    }
                    .artifacts
                    .resolvedArtifacts
                    .map {
                        it.filter(::isCompatible).map { it.file }
                    }
                }

        )
        zipProvider = project.registerPublishToCentralPortalTasks(
            kind = Kind.aggregation,
            inputFiles = allFiles,
            spec = spec,
            allowEmptyFiles = allowEmptyAggregation,
            publishAllChecksums = publishAllChecksums
        )
    }

    private fun checkDuplicateProjectNames() {
        if (allowDuplicateProjectNames.orElse(false).get()) {
            return
        }
        val allNames = mutableSetOf<String>()
        project.allprojects {
            check(!allNames.contains(it.name.lowercase())) {
                """

                 Nmcp: some projects have the same name: '${it.name}'. If your projects also have the same groupId, this can create issues when resolving the aggregation.
                 You can usually resolve this error by renaming your projects (including possibly your root project), or setting a distinct `group` in the colliding projects.
                 Or you can disable this check by calling `allowDuplicateProjectNames.set(true)`.
                 See https://github.com/gradle/gradle/issues/847 for more details.
                """.trimIndent()
            }
            allNames.add(it.name.lowercase())
        }
    }

    override fun centralPortal(action: Action<CentralPortalOptions>) {
        action.execute(spec)
    }

    override fun localRepository(action: Action<LocalRepositoryOptions>) {
        val options = project.objects.newInstance(LocalRepositoryOptions::class.java)
        action.execute(options)
        project.registerNmcpPublishFileByFileToFileSystemTask(
            taskName = "nmcpPublishAggregationTo${options.name.get().capitalizeFirstLetter()}Repository",
            inputFiles = project.zipTree(zipProvider),
            m2AbsolutePath = project.provider { project.file(options.path.get()).absolutePath },
            parallelism = project.provider { 1 },
        )
    }

    @Deprecated("Use the settings plugin or a convention plugin instead")
    override fun publishAllProjectsProbablyBreakingProjectIsolation() {
        check(project === project.rootProject) {
            "publishAllProjectsProbablyBreakingProjectIsolation() must be called from root project"
        }

        project.allprojects { aproject ->
            aproject.pluginManager.withPlugin("maven-publish") {
                aproject.pluginManager.apply("com.gradleup.nmcp")

                consumerConfiguration.configure {
                    it.dependencies.add(aproject.dependencies.create(aproject))
                }
            }
        }
    }

    abstract override val allowEmptyAggregation: Property<Boolean>

    abstract override val publishAllChecksums: Property<Boolean>

    abstract override val allowDuplicateProjectNames: Property<Boolean>
}

private fun isCompatible(artifactResult: ArtifactResult): Boolean {
    if (artifactResult !is ResolvedArtifactResult) {
        return false
    }
    val usage = artifactResult.variant.attributes.getAttribute(Usage.USAGE_ATTRIBUTE)
    return usage?.name == usageValue
}
