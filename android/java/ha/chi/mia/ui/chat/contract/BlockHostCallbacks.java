package ha.chi.mia.ui.chat.contract;

import ha.chi.mia.ui.model.DrawerModels;
import ha.chi.mia.ui.model.ImageBlock;
import ha.chi.mia.ui.model.LiveStatusModels;
import ha.chi.mia.ui.model.MathBlock;

import java.util.List;

/** Block 绑定器向聊天宿主派发交互事件与读取宿主态的单向回调契约。 */
public interface BlockHostCallbacks {
    void onCopyText(String text, String label);
    void onLinkClick(String url);
    void onImageClick(ImageBlock block);
    void onMathCardClick(MathBlock block);
    void onToggleToolGroup(String blockId);
    void onLongPressMessage(String msgId);
    boolean isToolGroupExpanded(String blockId);
    int getCodeScrollX(String blockId);
    void saveCodeScrollX(String blockId, int scrollX);

    /** P2：查询待确认权限完整元数据（含 ask_question 选项、suggestions 始终允许规则与敏感 guard）。 */
    default LiveStatusModels.PendingPermInfo getPendingPerm(String permId) {
        return null;
    }

    /** P2：查询当前工具组派出的子代理联络簿条目（供 AgentsCard 懒拉取入口展示）。 */
    default List<DrawerModels.AgentRecord> getAgentsForToolIds(List<String> toolIds) {
        return List.of();
    }

    /** P2：查询某条消息是否已加入书签。 */
    default boolean isMessageBookmarked(String msgId) {
        return false;
    }

    /** M2：查询长代码块是否已展开全部（默认折叠前 120 行）。 */
    default boolean isCodeExpanded(String blockId) {
        return false;
    }

    /** M2：持久化长代码块展开/收起状态。 */
    default void setCodeExpanded(String blockId, boolean expanded) {}
}
