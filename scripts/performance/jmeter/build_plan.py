"""Generate standard plugin-free JMX plans; checked-in plans can also be opened in JMeter GUI."""
from pathlib import Path
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
VARIABLES = ["perf_error_code", "perf_employee_slot", "perf_observation_b64", "perf_outcome", "perf_request_id", "perf_top_k_count", "perf_top_k_sha256",
    "perf_timing_contract", "perf_python_compute_ms", "perf_context_load_ms",
    "perf_retrieval_with_access_ms", "perf_generation_roundtrip_ms", "perf_release_access_ms",
    "perf_agent_total_ms", "perf_java_python_rpc_ms", "perf_java_controller_ms", "perf_delay_actual_ms",
    "perf_delay_target_ms", "perf_non_simulated_ms", "perf_java_admission_wait_ms", "perf_java_remote_call_ms"]


def prop(parent, name, value, tag="stringProp"):
    node = ET.SubElement(parent, tag, name=name); node.text = str(value)
    return node


def element(tree, tag, gui, name):
    node = ET.SubElement(tree, tag, guiclass=gui, testclass=tag, testname=name, enabled="true")
    children = ET.SubElement(tree, "hashTree")
    return node, children


def loop(parent, count):
    node = ET.SubElement(parent, "elementProp", name="ThreadGroup.main_controller", elementType="LoopController",
        guiclass="LoopControlPanel", testclass="LoopController", testname="Iterations", enabled="true")
    prop(node, "LoopController.continue_forever", "false", "boolProp")
    prop(node, "LoopController.loops", count)


def jsr(tree, tag, script, parameters=""):
    node, _ = element(tree, tag, "TestBeanGUI", script)
    for key, value in dict(scriptLanguage="groovy", parameters=parameters,
        filename="${__P(plan_dir)}/" + script, cacheKey="true", script="").items(): prop(node, key, value)


def http(tree, label, method, path, body=None, setup_phase=None):
    node, children = element(tree, "HTTPSamplerProxy", "HttpTestSampleGui", label)
    arguments = ET.SubElement(node, "elementProp", name="HTTPsampler.Arguments", elementType="Arguments")
    collection = ET.SubElement(arguments, "collectionProp", name="Arguments.arguments")
    if body is not None:
        argument = ET.SubElement(collection, "elementProp", name="", elementType="HTTPArgument")
        prop(argument, "HTTPArgument.always_encode", "false", "boolProp")
        prop(argument, "Argument.value", body); prop(argument, "Argument.metadata", "=")
    for key, value in {"domain":"${__P(server_host,127.0.0.1)}", "port":"${__P(server_port,8080)}",
        "protocol":"http", "path":path, "method":method, "contentEncoding":"UTF-8",
        "connect_timeout":"5000", "response_timeout":"60000"}.items(): prop(node, "HTTPSampler."+key, value)
    for key, value in {"postBodyRaw":body is not None, "follow_redirects":False, "auto_redirects":False,
                       "use_keepalive":True, "DO_MULTIPART_POST":False}.items():
        prop(node, "HTTPSampler."+key, str(value).lower(), "boolProp")
    if setup_phase:
        jsr(children, "JSR223PreProcessor", "prepare_setup.groovy")
        jsr(children, "JSR223PostProcessor", "check_setup.groovy", setup_phase)
    else:
        jsr(children, "JSR223PreProcessor", "prepare_probe.groovy")
        jsr(children, "JSR223PostProcessor", "check_probe.groovy")


def plan(mode):
    document = ET.Element("jmeterTestPlan", version="1.2", properties="5.0", jmeter="5.6.3")
    root = ET.SubElement(document, "hashTree")
    test, tree = element(root, "TestPlan", "TestPlanGui", "javaQA real TopK / simulated generation")
    prop(test, "TestPlan.functional_mode", "false", "boolProp")
    prop(test, "TestPlan.tearDown_on_shutdown", "true", "boolProp")
    args = ET.SubElement(test, "elementProp", name="TestPlan.user_defined_variables", elementType="Arguments")
    ET.SubElement(args, "collectionProp", name="Arguments.arguments")
    setup, setup_tree = element(tree, "SetupThreadGroup", "SetupThreadGroupGui", "Excluded setup and warmup")
    prop(setup, "ThreadGroup.on_sample_error", "stoptestnow")
    prop(setup, "ThreadGroup.num_threads", "1"); prop(setup, "ThreadGroup.ramp_time", "0"); loop(setup, "1")
    manager, _ = element(setup_tree, "CookieManager", "CookiePanel", "Setup session cookies")
    ET.SubElement(manager, "collectionProp", name="CookieManager.cookies")
    prop(manager, "CookieManager.clearEachIteration", "false", "boolProp")
    http(setup_tree, "setup/session", "GET", "/api/session", setup_phase="session")
    condition, condition_tree = element(setup_tree, "IfController", "IfControllerPanel", "Explicit local development login")
    prop(condition, "IfController.condition", "${__groovy(props.getProperty('auth_mode') == 'dev')}")
    prop(condition, "IfController.useExpression", "true", "boolProp")
    http(condition_tree, "setup/login", "POST", "/api/auth/dev-login", "{}", "login")
    http(setup_tree, "setup/chat", "POST", "/api/chats",
         '{"input":"JMeter performance setup; synthetic answers are not saved.","weight_mode":"fast"}', "chat")
    warm, warm_tree = element(setup_tree, "LoopController", "LoopControlPanel", "Excluded warmup")
    prop(warm, "LoopController.loops", "${__P(warmup,2)}")
    prop(warm, "LoopController.continue_forever", "false", "boolProp")
    http(warm_tree, "warmup", "POST", "/api/performance/ask", "${probe_json}")
    if mode == "closed":
        group, group_tree = element(tree, "ThreadGroup", "ThreadGroupGui", "Fixed concurrent HTTP probes")
        prop(group, "ThreadGroup.num_threads", "${__P(users,10)}")
        prop(group, "ThreadGroup.ramp_time", "${__P(ramp_seconds,0)}")
        loop(group, "${__P(loops,10)}")
    else:
        kind = "org.apache.jmeter.threads.openmodel.OpenModelThreadGroup"
        group, group_tree = element(tree, kind, "org.apache.jmeter.threads.openmodel.gui.OpenModelThreadGroupGui", "Open arrival schedule")
        prop(group, "OpenModelThreadGroup.schedule",
             "rate(${__P(rate,1)}/sec) random_arrivals(${__P(duration_seconds,60)} sec) rate(${__P(rate,1)}/sec) pause(${__P(drain_seconds,65)} sec)")
        prop(group, "OpenModelThreadGroup.random_seed", "${__P(arrival_seed,42)}")
    prop(group, "ThreadGroup.on_sample_error", "continue")
    data, _ = element(group_tree, "CSVDataSet", "TestBeanGUI", "Fixed question dataset")
    for key, value in dict(filename="${__P(queries_csv)}", fileEncoding="UTF-8", variableNames="query", delimiter=",",
                          shareMode="shareMode.all").items(): prop(data, key, value)
    for key, value in dict(ignoreFirstLine=False, quotedData=True, recycle=True, stopThread=False).items():
        prop(data, key, str(value).lower(), "boolProp")
    http(group_tree, "probe", "POST", "/api/performance/ask", "${probe_json}")
    teardown, teardown_tree = element(tree, "PostThreadGroup", "PostThreadGroupGui", "Excluded session logout")
    prop(teardown, "ThreadGroup.on_sample_error", "continue")
    prop(teardown, "ThreadGroup.num_threads", "1"); prop(teardown, "ThreadGroup.ramp_time", "0"); loop(teardown, "1")
    logout, logout_tree = element(teardown_tree, "IfController", "IfControllerPanel", "Logout only the session created by this run")
    prop(logout, "IfController.condition", "${__groovy(props.getProperty('auth_mode') == 'dev')}")
    prop(logout, "IfController.useExpression", "true", "boolProp")
    http(logout_tree, "teardown/logout", "DELETE", "/api/session", setup_phase="logout")
    ET.indent(document, space="  ")
    return ET.tostring(document, encoding="utf-8", xml_declaration=True)


def enterprise_plan(mode, track="retrieval"):
    document = ET.fromstring(plan("closed" if mode == "closed" else "arrival"))
    tree = document.find("hashTree/hashTree")
    # Remove the old shared-login/setup/logout groups and their paired trees.
    for tag in ("SetupThreadGroup", "PostThreadGroup"):
        node = tree.find(tag); index = list(tree).index(node)
        tree.remove(list(tree)[index+1]); tree.remove(node)
    clock, clock_tree = element(tree, "SetupThreadGroup", "SetupThreadGroupGui", "Load clock only; identities prepared outside JMeter")
    prop(clock, "ThreadGroup.num_threads", "1"); prop(clock, "ThreadGroup.ramp_time", "0"); loop(clock, "1")
    jsr(clock_tree, "JSR223Sampler", "load_clock.groovy")
    clock_tree.find("JSR223Sampler").set("testname", "load/clock")
    # Ensure the clock setup group is before the measured group in the file too.
    tree.remove(clock); tree.remove(clock_tree); tree.insert(0, clock_tree); tree.insert(0, clock)
    group = tree.find("ThreadGroup") if mode == "closed" else tree.find("org.apache.jmeter.threads.openmodel.OpenModelThreadGroup")
    group_tree = list(tree)[list(tree).index(group)+1]
    if mode != "closed":
        group.find("stringProp[@name='OpenModelThreadGroup.schedule']").text = "${__P(arrival_schedule)}"
    if track == "chat-read":
        sampler = group_tree.find("HTTPSamplerProxy")
        sampler.find("stringProp[@name='HTTPSampler.method']").text = "GET"
        sampler.find("stringProp[@name='HTTPSampler.path']").text = "/api/chats/${enterprise_chat}"
        sampler.find("boolProp[@name='HTTPSampler.postBodyRaw']").text = "false"
        arguments = sampler.find("elementProp/collectionProp")
        for argument in list(arguments): arguments.remove(argument)
        post = group_tree.find("hashTree/JSR223PostProcessor")
        post.find("stringProp[@name='filename']").text = "${__P(plan_dir)}/check_chat.groovy"
    elif track == "context-read":
        sampler = group_tree.find("HTTPSamplerProxy")
        sampler.find("stringProp[@name='HTTPSampler.path']").text = "/api/performance/context"
        post = group_tree.find("hashTree/JSR223PostProcessor")
        post.find("stringProp[@name='filename']").text = "${__P(plan_dir)}/check_context.groovy"
    ET.indent(document, space="  ")
    return ET.tostring(document, encoding="utf-8", xml_declaration=True)


if __name__ == "__main__":
    for mode in ("closed", "arrival"):
        (HERE / (mode + ".jmx")).write_bytes(plan(mode))
    for mode in ("closed", "arrival", "burst"):
        for track in ("retrieval", "chat-read", "context-read"):
            (HERE / f"enterprise-{mode}-{track}.jmx").write_bytes(enterprise_plan(mode, track))
