from tool_layer.registry import ToolRegistry


def test_legacy_library_flag_cannot_register_a_removed_tool(monkeypatch):
    monkeypatch.setenv("PERSONAL_LIBRARY_ENABLED", "true")
    monkeypatch.setenv("AGENTIC_EXPLORATION_ENABLED", "false")
    assert ToolRegistry().get_tool("search_library") is None
