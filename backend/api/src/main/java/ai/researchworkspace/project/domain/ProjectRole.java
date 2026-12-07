package ai.researchworkspace.project.domain;

/**
 * Project roles in ascending power (blueprint Ch.15.7). Declaration order matters: {@link #atLeast} compares ordinals.
 *
 * <table>
 *   <tr><th>Action</th><th>Viewer</th><th>Editor</th><th>Owner</th></tr>
 *   <tr><td>Read documents, findings, outputs</td><td>yes</td><td>yes</td><td>yes</td></tr>
 *   <tr><td>Upload, run agents, write notes</td><td>no</td><td>yes</td><td>yes</td></tr>
 *   <tr><td>Approve or reject findings, share outputs</td><td>no</td><td>yes</td><td>yes</td></tr>
 *   <tr><td>Manage members, archive, delete</td><td>no</td><td>no</td><td>yes</td></tr>
 * </table>
 */
public enum ProjectRole {
    VIEWER, EDITOR, OWNER;

    public boolean atLeast(ProjectRole minimum) {
        return compareTo(minimum) >= 0;
    }
}
