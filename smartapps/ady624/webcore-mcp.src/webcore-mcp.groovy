/*
 *  webCoRE MCP Server for Hubitat
 *
 *  Copyright 2026 webCoRE contributors
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.Field
import java.util.concurrent.Semaphore

@Field static final String APP_NAME='webCoRE MCP Server'
@Field static final String APP_VERSION='0.1.0'
@Field static final String BRIDGE_VERSION='1.0'
@Field static final String MODERN_PROTOCOL='2026-07-28'
@Field static final String LEGACY_PROTOCOL='2025-11-25'
@Field static final List<String> SUPPORTED_PROTOCOLS=['2026-07-28', '2025-11-25']
@Field static final Integer MAX_REQUEST_BYTES=96 * 1024
@Field static final Integer MAX_RESPONSE_BYTES=90 * 1024
@Field static final Integer MAX_SPEC_DEPTH=32
@Field static final Integer MAX_SPEC_NODES=1000
@Field static final Set<String> TRIGGER_COMPARISONS=['changes','changes_to','changes_away_from','changes_to_any_of','changes_away_from_any_of','drops','does_not_drop','drops_below','drops_to_or_below','remains_below','remains_below_or_equal_to','rises','does_not_rise','rises_above','rises_to_or_above','remains_above','remains_above_or_equal_to','enters_range','exits_range','remains_inside_of_range','remains_outside_of_range','receives','gets','gets_any','event_occurs','becomes_even','becomes_odd','remains_even','remains_odd','stays_unchanged','stays','stays_not','stays_away_from','stays_any_of','stays_away_from_any_of','stays_equal_to','stays_different_than','stays_less_than','stays_less_than_or_equal_to','stays_greater_than','stays_greater_than_or_equal_to','stays_inside_of_range','stays_outside_of_range','stays_even','stays_odd','arrives','executes','happens_daily_at'] as Set<String>
// Device-less (global/virtual) commands: valid in an action with an empty devices[] list.
@Field static final Set<String> GLOBAL_COMMANDS=['noop','wait','waitRandom','waitForTime','waitForDateTime','executePiston','pausePiston','resumePiston','executeRule','sendNotification','sendPushNotification','sendSMSNotification','log','httpRequest','setVariable','setState','setTileColor','setTileTitle','setTileOTitle','setTileText','setTileFooter','setTile','clearTile','setLocationMode','sendEmail','wolRequest','writeToFuelStream','iftttMaker','storeMedia','saveStateLocally','saveStateGlobally','loadStateLocally','loadStateGlobally','parseJson','cancelTasks','readFile','writeFile','appendFile','deleteFile','setAlarmSystemStatus','lifxScene','lifxState','lifxToggle','lifxBreathe','lifxPulse'] as Set<String>
@Field volatile static Map<String,Map> rateLimitFLD=[:]
@Field static final Semaphore rateLimitLockFLD=new Semaphore(1)


definition(
	name: APP_NAME,
	namespace: 'ady624',
	author: 'webCoRE contributors',
	description: 'Model Context Protocol companion for webCoRE',
	parent: 'ady624:webCoRE',
	category: 'Convenience',
	iconUrl: 'https://cdn.jsdelivr.net/gh/imnotbob/webCoRE@hubitat-patches/resources/icons/app-CoRE.png',
	iconX2Url: 'https://cdn.jsdelivr.net/gh/imnotbob/webCoRE@hubitat-patches/resources/icons/app-CoRE@2x.png',
	iconX3Url: 'https://cdn.jsdelivr.net/gh/imnotbob/webCoRE@hubitat-patches/resources/icons/app-CoRE@3x.png',
	documentationLink: 'https://wiki.webcore.co',
	importUrl: 'https://raw.githubusercontent.com/imnotbob/webCoRE/hubitat-patches/smartapps/ady624/webcore-mcp.src/webcore-mcp.groovy'
)

preferences {
	page(name: 'pageMain')
	page(name: 'pageRotateBearer')
	page(name: 'pageResetEndpoint')
}

mappings {
	path('/mcp') {
		action: [POST: 'apiMcp', GET: 'apiMethodNotAllowed', DELETE: 'apiMethodNotAllowed']
	}
}


def pageMain() {
	ensureBearerSecret()
	initializeEndpoint()
	Map bridge=ensureBridge(false)

	dynamicPage(name: 'pageMain', title: APP_NAME, install: true, uninstall: true) {
		section('Status') {
			paragraph "Version ${APP_VERSION}"
			paragraph bridge?.ok ? "Connected to webCoRE bridge ${bridge.data?.bridgeVersion ?: BRIDGE_VERSION}" : "Bridge unavailable: ${bridge?.error?.message ?: 'open the parent webCoRE app and enable MCP'}"
			input 'mcpEnabled', 'bool', title: 'Accept MCP requests?', defaultValue: true, required: true, submitOnChange: true
		}
		section('Connection') {
			paragraph 'The endpoint contains a Hubitat OAuth access token. Keep the complete URL private.'
			if(state.cloudMcpUrl) paragraph "Cloud endpoint: ${state.cloudMcpUrl}"
			if(state.localMcpUrl) paragraph "Local endpoint: ${state.localMcpUrl}"
			input 'requireBearer', 'bool', title: 'Require the additional bearer secret?', defaultValue: true, required: true, submitOnChange: true
			if(settings.requireBearer != false) paragraph "Bearer secret: ${state.bearerSecret}"
			href 'pageRotateBearer', title: 'Rotate bearer secret', description: 'Immediately invalidates the previous MCP bearer secret'
			href 'pageResetEndpoint', title: 'Rotate Hubitat OAuth endpoint', description: 'Immediately invalidates the previous endpoint URL'
		}
		section('Browser origins') {
			paragraph 'Non-browser clients normally omit Origin. If Origin is present, it must appear in this comma- or line-separated allowlist.'
			input 'allowedOrigins', 'text', title: 'Allowed Origin values', required: false
		}
		section('Logging') {
			input 'mcpLogging', 'enum', title: 'MCP app logging', options: ['none', 'errors', 'debug'], defaultValue: 'errors', required: true
			input 'readRateLimit', 'number', title: 'Maximum read requests per minute', range: '10..600', defaultValue: 120, required: true
			input 'writeRateLimit', 'number', title: 'Maximum mutation or execution requests per minute', range: '1..120', defaultValue: 20, required: true
		}
		section('Permissions') {
			paragraph 'Piston, device, execution, and destructive permissions are controlled by the parent webCoRE app. This child cannot expand its own domain permissions.'
		}
	}
}


def pageRotateBearer() {
	state.bearerSecret=UUID.randomUUID().toString()
	dynamicPage(name: 'pageRotateBearer', title: 'Bearer secret rotated', nextPage: 'pageMain') {
		section {
			paragraph "New bearer secret: ${state.bearerSecret}"
		}
	}
}


def pageResetEndpoint() {
	try {
		revokeAccessToken()
	} catch(ignored) {
		state.accessToken=null
	}
	state.remove('cloudMcpUrl')
	state.remove('localMcpUrl')
	initializeEndpoint()
	dynamicPage(name: 'pageResetEndpoint', title: 'OAuth endpoint rotated', nextPage: 'pageMain') {
		section {
			paragraph 'The previous endpoint has been revoked.'
			if(state.cloudMcpUrl) paragraph "Cloud endpoint: ${state.cloudMcpUrl}"
			if(state.localMcpUrl) paragraph "Local endpoint: ${state.localMcpUrl}"
		}
	}
}


void installed() {
	initialize()
}


void updated() {
	initialize()
}


void uninstalled() {
	try {
		parent?.mcpUnregister(app.id.toString(), (String)state.bridgeToken)
	} catch(ignored) {
	}
	try {
		revokeAccessToken()
	} catch(ignored) {
	}
}


private void initialize() {
	ensureBearerSecret()
	initializeEndpoint()
	ensureBridge(true)
}


private void ensureBearerSecret() {
	if(!(String)state.bearerSecret) state.bearerSecret=UUID.randomUUID().toString()
}


private void initializeEndpoint(Boolean retry=true) {
	String token=(String)state.accessToken
	if(!token) {
		try {
			token=createAccessToken()
		} catch(e) {
			if(retry) {
				enableOauth()
				initializeEndpoint(false)
				return
			}
			logError("Unable to initialize OAuth endpoint: ${e}")
			return
		}
	}
	if(token) {
		state.cloudMcpUrl="${fullApiServerUrl('mcp')}?access_token=${token}".toString()
		state.localMcpUrl="${fullLocalApiServerUrl('mcp')}?access_token=${token}".toString()
	}
}


private void enableOauth() {
	Map requestParams=[
		uri: "http://localhost:8080/app/edit/update?_action_update=Update&oauthEnabled=true&id=${app.appTypeId}".toString(),
		headers: ['Content-Type': 'text/html;charset=utf-8']
	]
	try {
		httpPost(requestParams) { ignored -> }
	} catch(e) {
		logError("Unable to enable OAuth: ${e}")
	}
}


private Map ensureBridge(Boolean force) {
	if(!parent) return bridgeError('BRIDGE_PARENT_MISSING', 'The parent webCoRE app is unavailable')
	if(!force && state.bridgeToken && state.bridgeInfo instanceof Map) return [ok: true, data: state.bridgeInfo]
	try {
		Map result=(Map)parent.mcpRegister(app.id.toString())
		if(result?.ok && result.data?.token) {
			if(!compatibleBridge(result.data.bridgeVersion?.toString())) return bridgeError('BRIDGE_VERSION_UNSUPPORTED', "Parent bridge ${result.data.bridgeVersion} is incompatible with child bridge ${BRIDGE_VERSION}")
			state.bridgeToken=result.data.token
			state.bridgeInfo=result.data.findAll { key, ignored -> key != 'token' }
		}
		return result ?: bridgeError('BRIDGE_REGISTRATION_FAILED', 'The parent returned no bridge registration result')
	} catch(e) {
		logError("Bridge registration failed: ${e}")
		return bridgeError('BRIDGE_REGISTRATION_FAILED', 'Unable to register with the parent webCoRE app')
	}
}


private Map callParent(String operation, Map args=[:], Boolean retry=true) {
	Map registration=ensureBridge(false)
	if(!registration?.ok) return registration
	try {
		Map result=(Map)parent.mcpDispatch(app.id.toString(), (String)state.bridgeToken, operation, args ?: [:])
		if(!result?.ok && retry && result?.error?.code == 'BRIDGE_AUTH_FAILED') {
			state.remove('bridgeToken')
			state.remove('bridgeInfo')
			ensureBridge(true)
			return callParent(operation, args, false)
		}
		if(result?.ok && result.data?.bridgeVersion && !compatibleBridge(result.data.bridgeVersion?.toString())) return bridgeError('BRIDGE_VERSION_UNSUPPORTED', "Parent bridge ${result.data.bridgeVersion} is incompatible with child bridge ${BRIDGE_VERSION}")
		return result ?: bridgeError('BRIDGE_EMPTY_RESPONSE', "No response for ${operation}")
	} catch(e) {
		logError("Parent operation ${operation} failed: ${e}")
		return bridgeError('BRIDGE_CALL_FAILED', "Parent operation ${operation} failed")
	}
}


private static Boolean compatibleBridge(String version){
	if(!version) return false
	return version.tokenize('.')[0]==BRIDGE_VERSION.tokenize('.')[0]
}


private static Map bridgeError(String code, String message, Object details=null) {
	Map error=[code: code, message: message]
	if(details != null) error.details=details
	return [ok: false, error: error]
}


def apiMethodNotAllowed() {
	logDebug("apiMethodNotAllowed invoked for ${request?.requestSource} method")
	return renderJson(rpcError(null, -32600, 'The MCP endpoint accepts HTTP POST only'), 405)
}


def apiMcp() {
	logDebug('apiMcp invoked')
	try {
		return apiMcpHandle()
	} catch(Throwable t) {
		logError("Unhandled MCP error: ${t}")
		return renderJson(rpcError(null, -32603, "Internal MCP error: ${t.message ?: t}".toString()), 500)
	}
}


private def apiMcpHandle() {
	if(settings.mcpEnabled == false) {
		return renderJson(rpcError(null, -32000, 'The MCP server is disabled'), 503)
	}
	if(!validOrigin()) {
		return renderJson(rpcError(null, -32000, 'Origin is not allowed'), 403)
	}
	if(!validBearer()) {
		return renderJson(rpcError(null, -32000, 'Bearer authorization failed'), 401)
	}

	Map message
	try {
		def parsed=request?.JSON
		if(!(parsed instanceof Map)) {
			return renderJson(rpcError(null, -32600, 'Expected one JSON-RPC request object'), 400)
		}
		message=(Map)parsed
	} catch(e) {
		return renderJson(rpcError(null, -32700, 'Invalid JSON'), 400)
	}

	if(JsonOutput.toJson(message).getBytes('UTF-8').length > MAX_REQUEST_BYTES) {
		return renderJson(rpcError(message.id, -32600, 'MCP request exceeds the configured size limit'), 413)
	}
	if(message.jsonrpc != '2.0' || !(message.method instanceof String)) {
		return renderJson(rpcError(message.id, -32600, 'Invalid JSON-RPC request'), 400)
	}
	Map rateError=checkRateLimit(message)
	if(rateError){
		return renderJson(rpcError(message.id,-32000,(String)rateError.message,[retryAfterMs:rateError.retryAfterMs]),429)
	}

	Boolean notification=message.id == null
	String method=(String)message.method
	Map params=message.params instanceof Map ? (Map)message.params : [:]
	logDebug("MCP request method=${method} id=${message.id} protocolVersion=${params.protocolVersion} Accept=${requestHeader('Accept')} Accept-Encoding=${requestHeader('Accept-Encoding')} MCP-Protocol-Version=${requestHeader('MCP-Protocol-Version')}")
	Boolean modern=isModernRequest(method, params)
	// Enforce the strict modern-header binding only when the client opts in by supplying params._meta.
	// Real clients (e.g. ChatGPT) advertise the modern protocol via the MCP-Protocol-Version header
	// but do not send the bespoke _meta contract, so requiring it would break interoperability.
	if(modern && params._meta instanceof Map) {
		Map headerError=validateModernHeaders(method, params)
		if(headerError) {
			return renderJson(rpcError(message.id, (Integer)(headerError.code ?: -32020), (String)headerError.message, headerError.data), 400)
		}
	}

	if(notification) {
		handleNotification(method, params)
		return render(contentType: 'text/plain', data: '', status: 202)
	}

	Map dispatch=dispatchRequest(message.id, method, params, modern)
	logDebug("MCP response method=${method} httpStatus=${dispatch.httpStatus ?: 200} body=${JsonOutput.toJson(dispatch.body)}")
	return renderJson((Map)dispatch.body, (Integer)(dispatch.httpStatus ?: 200))
}


private Map dispatchRequest(def id, String method, Map params, Boolean modern) {
	switch(method) {
		case 'server/discover':
			if(!modern) return dispatchError(id, -32601, 'server/discover requires MCP 2026-07-28', 404)
			return dispatchResult(id, modernResult([
				supportedVersions: SUPPORTED_PROTOCOLS,
				capabilities: serverCapabilities(),
				instructions: serverInstructions(),
				ttlMs: 300000,
				cacheScope: 'private'
			]), 200)
		case 'initialize':
			return dispatchResult(id, initializeResult(params), 200)
		case 'ping':
			return dispatchResult(id, modern ? modernResult([:]) : [:], 200)
		case 'tools/list':
			return dispatchResult(id, listToolsResult(modern), 200)
		case 'tools/call':
			return callToolRequest(id, params, modern)
		case 'resources/list':
			return dispatchResult(id, listResourcesResult(modern), 200)
		case 'resources/templates/list':
			return dispatchResult(id, listResourceTemplatesResult(modern), 200)
		case 'resources/read':
			return readResourceRequest(id, params, modern)
		default:
			return dispatchError(id, -32601, "Method not found: ${method}", modern ? 404 : 200)
	}
}


private void handleNotification(String method, Map params) {
	if(method == 'notifications/initialized') {
		logDebug('Legacy MCP client initialized')
		return
	}
	if(method == 'notifications/cancelled') return
	logDebug("Ignoring unsupported MCP notification ${method}")
}


private Map callToolRequest(def id, Map params, Boolean modern) {
	String name=params.name instanceof String ? (String)params.name : null
	if(!name) return dispatchError(id, -32602, 'Tool name is required', 200)
	Map args=params.arguments instanceof Map ? (Map)params.arguments : [:]
	Set<String> known=toolDefinitions().collect { (String)it.name } as Set<String>
	if(!known.contains(name)) return dispatchError(id, -32602, "Unknown or unavailable tool: ${name}", 200)
	String argumentError=validateToolArguments(name,args)
	if(argumentError) return dispatchError(id,-32602,argumentError,200)

	Map outcome
	switch(name) {
		case 'webcore.instance.get':
			outcome=callParent('instance.get')
			break
		case 'webcore.device.list':
			outcome=callParent('device.list', args)
			break
		case 'webcore.device.access.update':
			outcome=callParent('device.access.update', args)
			break
		case 'webcore.piston.list':
			outcome=callParent('piston.list', args)
			break
		case 'webcore.piston.get':
			outcome=callParent('piston.get', args)
			break
		case 'webcore.piston.logic.validate':
			outcome=validatePistonSpec(args)
			break
		case 'webcore.piston.create':
			outcome=createPistonFromSpec(args)
			break
		case 'webcore.piston.update':
			outcome=updatePistonFromSpec(args)
			break
		case 'webcore.piston.execute':
			outcome=callParent('piston.execute', args)
			break
		default:
			return dispatchError(id, -32602, "Unknown tool: ${name}", 200)
	}

	Map result=toolResult(outcome, modern)
	return dispatchResult(id, result, 200)
}


private static String validateToolArguments(String name,Map args){
	Map<String,Set<String>> allowed=[
		'webcore.instance.get':[] as Set<String>,
		'webcore.device.list':['includeDetails','offset','limit'] as Set<String>,
		'webcore.device.access.update':['action','deviceIds'] as Set<String>,
		'webcore.piston.list':[] as Set<String>,
		'webcore.piston.get':['pistonId'] as Set<String>,
		'webcore.piston.logic.validate':['spec','includeNative'] as Set<String>,
		'webcore.piston.create':['spec','author','category','bin','idempotencyKey'] as Set<String>,
		'webcore.piston.update':['pistonId','spec','category','idempotencyKey'] as Set<String>,
		'webcore.piston.execute':['pistonId','arguments','idempotencyKey'] as Set<String>
	]
	Set<String> extra=(args.keySet() as Set<String>)-allowed[name]
	if(extra) return "Unknown argument(s): ${extra.sort().join(', ')}"
	if(name in ['webcore.piston.get','webcore.piston.execute'] && (!(args.pistonId instanceof String) || !args.pistonId)) return 'pistonId must be a non-empty string'
	if(name=='webcore.piston.update' && (!(args.pistonId instanceof String) || !args.pistonId)) return 'pistonId must be a non-empty string'
	if(name in ['webcore.piston.logic.validate','webcore.piston.create','webcore.piston.update'] && !(args.spec instanceof Map)) return 'spec must be an object'
	if(name=='webcore.device.access.update'){
		if(!(args.action in ['enable_for_webcore','disable_mcp_grant'])) return 'action must be enable_for_webcore or disable_mcp_grant'
		if(!(args.deviceIds instanceof List) || !args.deviceIds || !args.deviceIds.every{ it instanceof String && it }) return 'deviceIds must be a non-empty array of strings'
	}
	if(args.containsKey('includeDetails') && !(args.includeDetails instanceof Boolean)) return 'includeDetails must be boolean'
	if(args.containsKey('offset') && (!(args.offset instanceof Number) || args.offset<0)) return 'offset must be a non-negative integer'
	if(args.containsKey('limit') && (!(args.limit instanceof Number) || args.limit<1 || args.limit>100)) return 'limit must be between 1 and 100'
	if(args.containsKey('includeNative') && !(args.includeNative instanceof Boolean)) return 'includeNative must be boolean'
	if(args.containsKey('arguments') && !(args.arguments instanceof Map)) return 'arguments must be an object'
	if(args.idempotencyKey!=null && (!(args.idempotencyKey instanceof String) || args.idempotencyKey.length()<8 || args.idempotencyKey.length()>128)) return 'idempotencyKey must be a string between 8 and 128 characters'
	return null
}


private Map validatePistonSpec(Map args) {
	if(!(args.spec instanceof Map)) return bridgeError('SPEC_REQUIRED', 'spec must be a PistonSpec object')
	Map compiled=compilePistonSpec((Map)args.spec)
	if(!compiled.valid) return [ok: false, error: [code: 'SPEC_INVALID', message: 'PistonSpec validation failed', details: compiled.diagnostics], data: [valid: false, diagnostics: compiled.diagnostics]]
	Map parentValidation=callParent('piston.validate', [definition: compiled.definition])
	if(!parentValidation?.ok) return parentValidation
	Map data=[
		valid: parentValidation.data?.valid == true,
		diagnostics: (compiled.diagnostics ?: []) + (parentValidation.data?.diagnostics ?: []),
		normalizedSpec: compiled.normalizedSpec,
		summary: summarizeSpec((Map)compiled.normalizedSpec)
	]
	if(args.includeNative == true) data.nativeDefinition=compiled.definition
	return [ok: data.valid, data: data, error: data.valid ? null : [code: 'SPEC_INVALID', message: 'Compiled piston failed parent validation', details: data.diagnostics]]
}


private Map createPistonFromSpec(Map args) {
	if(!(args.spec instanceof Map)) return bridgeError('SPEC_REQUIRED', 'spec must be a PistonSpec object')
	Map compiled=compilePistonSpec((Map)args.spec)
	if(!compiled.valid) return bridgeError('SPEC_INVALID', 'PistonSpec validation failed', compiled.diagnostics)
	return callParent('piston.create', [
		definition: compiled.definition,
		author: args.author,
		category: args.category,
		bin: args.bin,
		idempotencyKey: args.idempotencyKey
	])
}


private Map updatePistonFromSpec(Map args) {
	if(!(args.pistonId instanceof String) || !args.pistonId) return bridgeError('PISTON_ID_REQUIRED', 'pistonId must be a non-empty string')
	if(!(args.spec instanceof Map)) return bridgeError('SPEC_REQUIRED', 'spec must be a PistonSpec object')
	Map compiled=compilePistonSpec((Map)args.spec)
	if(!compiled.valid) return bridgeError('SPEC_INVALID', 'PistonSpec validation failed', compiled.diagnostics)
	return callParent('piston.update', [
		pistonId: args.pistonId,
		definition: compiled.definition,
		category: args.category,
		idempotencyKey: args.idempotencyKey
	])
}


private Map toolResult(Map outcome, Boolean modern) {
	Boolean ok=outcome?.ok == true
	def payload=ok ? outcome.data : [error: outcome?.error ?: [code: 'UNKNOWN', message: 'Unknown tool failure'], data: outcome?.data]
	Map result=[
		content: [[type: 'text', text: JsonOutput.toJson(payload)]],
		structuredContent: payload,
		isError: !ok
	]
	if(modern) result.resultType='complete'
	result._meta=serverMeta()
	return result
}


private Map listToolsResult(Boolean modern) {
	Map result=[tools: toolDefinitions()]
	if(modern) {
		result.resultType='complete'
		result.ttlMs=60000
		result.cacheScope='private'
	}
	result._meta=serverMeta()
	return result
}


private List<Map> toolDefinitions() {
	Map bridge=callParent('bridge.info')
	Map features=bridge?.ok && bridge.data?.features instanceof Map ? (Map)bridge.data.features : [:]
	List<Map> tools=[]
	if(features.read == true) {
		tools << tool('webcore.instance.get', 'Get webCoRE instance', 'Return sanitized information about this webCoRE instance.', emptySchema(), true, false, true)
		tools << tool('webcore.device.list', 'List webCoRE devices', 'List parent-authorized and MCP-manageable devices using opaque IDs. Follow nextOffset until absent.', objectSchema([
			includeDetails: [type: 'boolean', default: false],
			offset: [type: 'integer', minimum: 0, default: 0],
			limit: [type: 'integer', minimum: 1, maximum: 100, default: 50]
		]), true, false, true)
		tools << tool('webcore.piston.list', 'List pistons', 'List piston metadata, active state, build, and scheduling information.', emptySchema(), true, false, true)
		tools << tool('webcore.piston.get', 'Get piston', 'Return a piston native definition and revision metadata.', objectSchema([pistonId: [type: 'string']], ['pistonId']), true, false, true)
	}
	if(features.deviceWrite == true) {
		tools << tool('webcore.device.access.update', 'Update MCP device grant', 'Enable a parent-preauthorized device through dev:mcp or remove only that MCP grant.', objectSchema([
			action: [type: 'string', enum: ['enable_for_webcore', 'disable_mcp_grant']],
			deviceIds: [type: 'array', items: [type: 'string'], minItems: 1]
		], ['action', 'deviceIds']), false, false, true)
	}
	if(features.author == true) {
		tools << tool('webcore.piston.logic.validate', 'Validate piston logic', 'Compile PistonSpec v1 into native webCoRE logic and validate it without saving. Read resource webcore://schema/piston-spec/v1 first for the required structure and a worked example.', objectSchema([
			spec: [type: 'object', description: 'PistonSpec v1. Triggers are expressed as if-conditions (no top-level triggers). Actions need a non-empty devices[] and tasks[] with a command. See webcore://schema/piston-spec/v1.'],
			includeNative: [type: 'boolean', default: false]
		], ['spec']), true, false, true)
		tools << tool('webcore.piston.create', 'Create piston logic', 'Compile, validate, and create a new piston containing the supplied PistonSpec logic. Read resource webcore://schema/piston-spec/v1 first and validate with webcore.piston.logic.validate before creating.', objectSchema([
			spec: [type: 'object', description: 'PistonSpec v1. Triggers are expressed as if-conditions (no top-level triggers). Actions need a non-empty devices[] and tasks[] with a command. See webcore://schema/piston-spec/v1.'],
			author: [type: 'string'],
			category: [type: ['string', 'integer']],
			bin: [type: 'string'],
			idempotencyKey: [type: 'string', minLength: 8, maxLength: 128]
		], ['spec']), false, false, false)
		tools << tool('webcore.piston.update', 'Update piston logic', 'Compile, validate, and REPLACE an existing piston\'s logic (identified by pistonId from webcore.piston.list) with the supplied PistonSpec. Read webcore://schema/piston-spec/v1 and validate with webcore.piston.logic.validate first.', objectSchema([
			pistonId: [type: 'string'],
			spec: [type: 'object', description: 'PistonSpec v1 that fully replaces the existing piston logic. See webcore://schema/piston-spec/v1.'],
			category: [type: ['string', 'integer']],
			idempotencyKey: [type: 'string', minLength: 8, maxLength: 128]
		], ['pistonId', 'spec']), false, false, true)
	}
	if(features.execute == true) {
		tools << tool('webcore.piston.execute', 'Execute piston', 'Queue an external execution event for a piston. Device and external network actions may occur.', objectSchema([
			pistonId: [type: 'string'],
			arguments: [type: 'object'],
			idempotencyKey: [type: 'string', minLength: 8, maxLength: 128]
		], ['pistonId']), false, false, false, true)
	}
	return tools
}


private static Map tool(String name, String title, String description, Map inputSchema, Boolean readOnly, Boolean destructive, Boolean idempotent, Boolean openWorld=false) {
	return [
		name: name,
		title: title,
		description: description,
		inputSchema: inputSchema,
		annotations: [readOnlyHint: readOnly, destructiveHint: destructive, idempotentHint: idempotent, openWorldHint: openWorld]
	]
}


private static Map emptySchema() {
	return [type: 'object', additionalProperties: false]
}


private static Map objectSchema(Map properties, List<String> required=[]) {
	Map schema=[type: 'object', properties: properties ?: [:], additionalProperties: false]
	if(required) schema.required=required
	return schema
}


private Map listResourcesResult(Boolean modern) {
	List<Map> resources=[
		[uri: 'webcore://schema/piston-spec/v1', name: 'PistonSpec v1', title: 'Piston authoring schema', description: 'Semantic schema accepted by piston authoring tools.', mimeType: 'application/json'],
		[uri: 'webcore://schema/grammar/v1', name: 'webCoRE grammar', title: 'webCoRE conditional and expression grammar', description: 'Comprehensive reference for statements, conditions, comparisons by data type, operators, durations, operands, tasks, restrictions, variables, and the expression language.', mimeType: 'application/json'],
		[uri: 'webcore://instance', name: 'webCoRE instance', mimeType: 'application/json'],
		[uri: 'webcore://devices', name: 'webCoRE devices', mimeType: 'application/json'],
		[uri: 'webcore://pistons', name: 'webCoRE pistons', mimeType: 'application/json']
	]
	Map result=[resources: resources]
	if(modern) {
		result.resultType='complete'
		result.ttlMs=60000
		result.cacheScope='private'
	}
	result._meta=serverMeta()
	return result
}


private Map listResourceTemplatesResult(Boolean modern) {
	Map result=[resourceTemplates: [[
		uriTemplate: 'webcore://pistons/{pistonId}',
		name: 'Piston definition',
		description: 'Read one piston definition by opaque piston ID.',
		mimeType: 'application/json'
	]]]
	if(modern) {
		result.resultType='complete'
		result.ttlMs=60000
		result.cacheScope='private'
	}
	result._meta=serverMeta()
	return result
}


private Map readResourceRequest(def id, Map params, Boolean modern) {
	String uri=params.uri instanceof String ? (String)params.uri : null
	if(!uri) return dispatchError(id, -32602, 'Resource URI is required', 200)
	Map outcome
	if(uri == 'webcore://schema/piston-spec/v1') outcome=[ok: true, data: pistonSpecReference()]
	else if(uri == 'webcore://schema/grammar/v1') outcome=[ok: true, data: pistonGrammarReference()]
	else if(uri == 'webcore://instance') outcome=callParent('instance.get')
	else if(uri == 'webcore://devices') outcome=callParent('device.list', [includeDetails: false, offset: 0, limit: 100])
	else if(uri == 'webcore://pistons') outcome=callParent('piston.list')
	else if(uri.startsWith('webcore://pistons/')) {
		String pistonId=uri.substring('webcore://pistons/'.length())
		if(!pistonId || pistonId.contains('/')) return dispatchError(id, modern ? -32602 : -32002, 'Resource not found', 200)
		outcome=callParent('piston.get', [pistonId: pistonId])
	} else return dispatchError(id, modern ? -32602 : -32002, 'Resource not found', 200)

	if(!outcome?.ok) return dispatchError(id, modern ? -32602 : -32002, (String)(outcome?.error?.message ?: 'Resource not found'), 200, outcome?.error)
	Map result=[contents: [[uri: uri, mimeType: 'application/json', text: JsonOutput.toJson(outcome.data)]]]
	if(modern) {
		result.resultType='complete'
		result.ttlMs=30000
		result.cacheScope='private'
	}
	result._meta=serverMeta()
	return dispatchResult(id, result, 200)
}


private Map compilePistonSpec(Map sourceSpec) {
	Map spec=deepCopy(sourceSpec)
	List<Map> diagnostics=[]
	Map counter=[nodes: 0]
	if("${spec.version ?: '1'}" != '1') addDiagnostic(diagnostics, 'error', 'SPEC_VERSION_UNSUPPORTED', '/version', 'Only PistonSpec version 1 is supported')
	String name=spec.name instanceof String ? spec.name.trim() : ''
	if(!name) addDiagnostic(diagnostics, 'error', 'SPEC_NAME_REQUIRED', '/name', 'Piston name is required')
	if(!(spec.statements instanceof List)) addDiagnostic(diagnostics, 'error', 'SPEC_STATEMENTS_REQUIRED', '/statements', 'statements must be an array')
	Set<String> allowedTop=['version','name','description','options','variables','restrictions','restrictionsOperator','restrictionsNot','statements'] as Set<String>
	Set<String> unknownTop=(spec.keySet() as Set<String>)-allowedTop
	if(unknownTop) addDiagnostic(diagnostics, 'error', 'SPEC_UNKNOWN_FIELD', '/', "Unknown top-level field(s): ${unknownTop.sort().join(', ')}. Triggers are not a top-level concept; express a trigger as an 'if' statement whose condition subscribes to a device attribute (e.g. motion == active) with the action in its 'then' branch, or as an 'on' event statement.".toString())

	Map definition=[
		n: name,
		o: compileOptions(spec.options instanceof Map ? (Map)spec.options : [:]),
		r: compileRestrictions(spec.restrictions instanceof List ? (List)spec.restrictions : [], '/restrictions', diagnostics, counter, 1),
		rn: spec.restrictionsNot == true,
		rop: normalizeGroupOperator(spec.restrictionsOperator),
		s: compileStatements(spec.statements instanceof List ? (List)spec.statements : [], '/statements', diagnostics, counter, 1),
		v: compileVariables(spec.variables instanceof List ? (List)spec.variables : [], '/variables', diagnostics, counter),
		z: spec.description instanceof String ? spec.description : ''
	]
	if(counter.nodes > MAX_SPEC_NODES) addDiagnostic(diagnostics, 'error', 'SPEC_TOO_MANY_NODES', '/', "Piston contains ${counter.nodes} nodes; maximum is ${MAX_SPEC_NODES}")
	Boolean valid=!diagnostics.any { it.severity == 'error' }
	return [valid: valid, diagnostics: diagnostics, normalizedSpec: spec, definition: definition]
}


private Map compileOptions(Map options) {
	Map result=[:]
	Map mappings=[
		automaticState: 'mps',
		parallelExecution: 'pep',
		commandOptimizations: 'dco',
		conditionOptimizations: 'cto',
		disableEventSubscriptions: 'des',
		allowPrescheduledTasks: 'aps',
		ignoreSslErrors: 'ish'
	]
	mappings.each { semantic, nativeKey ->
		if(options.containsKey(semantic)) result[nativeKey]=options[semantic] == true ? 1 : 0
	}
	if(options.commandDelayMs != null) result.ced=asInteger(options.commandDelayMs, 0)
	return result
}


private List<Map> compileStatements(List nodes, String path, List<Map> diagnostics, Map counter, Integer depth) {
	List<Map> result=[]
	nodes.eachWithIndex { node, index ->
		if(node instanceof Map) result << compileStatement((Map)node, "${path}/${index}".toString(), diagnostics, counter, depth)
		else addDiagnostic(diagnostics, 'error', 'STATEMENT_OBJECT_REQUIRED', "${path}/${index}".toString(), 'Statement must be an object')
	}
	return result.findAll { it }
}


private Map compileStatement(Map node, String path, List<Map> diagnostics, Map counter, Integer depth) {
	counter.nodes=(counter.nodes ?: 0) + 1
	if(depth > MAX_SPEC_DEPTH) {
		addDiagnostic(diagnostics, 'error', 'SPEC_DEPTH_EXCEEDED', path, "Maximum nesting depth is ${MAX_SPEC_DEPTH}")
		return [:]
	}
	String kind=(node.kind ?: node.type ?: '').toString()
	Map result=commonStatement(node, path, diagnostics, counter, depth)
	result.t=kind
	switch(kind) {
		case 'action':
			result.d=stringList(node.devices, "${path}/devices", diagnostics)
			result.k=compileTasks(node.tasks instanceof List ? (List)node.tasks : [], "${path}/tasks", diagnostics, counter, depth + 1)
			Boolean needsDevice=((List)result.k).any { it instanceof Map && !GLOBAL_COMMANDS.contains(((Map)it).c) }
			if(!result.d && needsDevice) addDiagnostic(diagnostics, 'error', 'ACTION_DEVICES_REQUIRED', "${path}/devices", 'This action targets device commands, so it requires a non-empty devices array of opaque device IDs. (Device-less commands like sendPushNotification/sendNotification/log/setVariable do not need devices.) Statement-level "deviceId"/"command" fields are not supported; declare devices here and put each command in tasks[].')
			if(!result.k) addDiagnostic(diagnostics, 'error', 'ACTION_TASKS_REQUIRED', "${path}/tasks", 'An action requires a non-empty tasks array; each task needs a "command" (e.g. "on", "sendPushNotification", "log") and its "arguments".')
			break
		case 'if':
			result.o=normalizeGroupOperator(node.operator)
			result.n=node.not == true
			result.c=compileConditions(conditionListFrom(node), "${path}/conditions", diagnostics, counter, depth + 1)
			result.s=compileStatements(statementList(node, 'then', 'statements'), "${path}/then", diagnostics, counter, depth + 1)
			result.e=compileStatements(statementList(node, 'else', 'elseStatements'), "${path}/else", diagnostics, counter, depth + 1)
			result.ei=compileElseIf(node.elseIf instanceof List ? (List)node.elseIf : [], "${path}/elseIf", diagnostics, counter, depth + 1)
			if(!result.c) addDiagnostic(diagnostics, 'error', 'IF_CONDITIONS_REQUIRED', "${path}/conditions", 'An "if" statement requires at least one condition in "conditions". Each condition needs "left" (usually a deviceAttribute), "comparison", and "right". See webcore://schema/piston-spec/v1.')
			warnAndedTriggers((List)result.c, (String)result.o, "${path}/conditions".toString(), diagnostics)
			break
		case 'do':
			result.s=compileStatements(statementList(node, 'statements', 'do'), "${path}/statements", diagnostics, counter, depth + 1)
			break
		case 'on':
			result.a='1'
			result.o='or'
			result.n=false
			result.c=compileEvents(node.events instanceof List ? (List)node.events : [], "${path}/events", diagnostics, counter, depth + 1)
			result.s=compileStatements(statementList(node, 'statements', 'then'), "${path}/statements", diagnostics, counter, depth + 1)
			break
		case 'while':
		case 'repeat':
			result.o=normalizeGroupOperator(node.operator)
			result.n=node.not == true
			result.c=compileConditions(conditionListFrom(node), "${path}/conditions", diagnostics, counter, depth + 1)
			result.s=compileStatements(statementList(node, 'statements', 'then'), "${path}/statements", diagnostics, counter, depth + 1)
			if(!result.c) addDiagnostic(diagnostics, 'error', 'LOOP_CONDITIONS_REQUIRED', "${path}/conditions", "A \"${kind}\" statement requires at least one condition in \"conditions\".".toString())
			warnAndedTriggers((List)result.c, (String)result.o, "${path}/conditions".toString(), diagnostics)
			break
		case 'for':
			result.x=(node.variable ?: '$index').toString()
			result.lo=compileOperand(node.start, "${path}/start", diagnostics, counter, depth + 1)
			result.lo2=compileOperand(node.end, "${path}/end", diagnostics, counter, depth + 1)
			result.lo3=compileOperand(node.step != null ? node.step : [kind: 'constant', value: 1, dataType: 'decimal'], "${path}/step", diagnostics, counter, depth + 1)
			result.s=compileStatements(statementList(node, 'statements', 'then'), "${path}/statements", diagnostics, counter, depth + 1)
			break
		case 'each':
			result.x=(node.variable ?: '$device').toString()
			result.lo=compileOperand(node.devices instanceof Map ? node.devices : [kind: 'devices', deviceIds: node.devices], "${path}/devices", diagnostics, counter, depth + 1)
			result.s=compileStatements(statementList(node, 'statements', 'then'), "${path}/statements", diagnostics, counter, depth + 1)
			break
		case 'every':
			result.a='1'
			result.lo=compileDurationOperand(node.interval, "${path}/interval", diagnostics, counter, depth + 1)
			result.lo2=compileOperand(node.at != null ? node.at : [kind: 'constant', value: 0, dataType: 'time'], "${path}/at", diagnostics, counter, depth + 1)
			result.lo3=compileDurationOperand(node.offset != null ? node.offset : [amount: 0, unit: 'm'], "${path}/offset", diagnostics, counter, depth + 1)
			result.s=compileStatements(statementList(node, 'statements', 'then'), "${path}/statements", diagnostics, counter, depth + 1)
			break
		case 'switch':
			result.lo=compileOperand(node.value, "${path}/value", diagnostics, counter, depth + 1)
			result.ctp=(node.traversalPolicy ?: 'i').toString()
			result.cs=compileCases(node.cases instanceof List ? (List)node.cases : [], "${path}/cases", diagnostics, counter, depth + 1)
			result.e=compileStatements(statementList(node, 'else', 'elseStatements'), "${path}/else", diagnostics, counter, depth + 1)
			break
		case 'exit':
			result.lo=compileOperand(node.message != null ? node.message : [kind: 'constant', value: '', dataType: 'string'], "${path}/message", diagnostics, counter, depth + 1)
			break
		case 'break':
			break
		default:
			addDiagnostic(diagnostics, 'error', 'STATEMENT_KIND_UNSUPPORTED', "${path}/kind", "Unsupported statement kind: ${kind}")
	}
	return result
}


private Map commonStatement(Map node, String path, List<Map> diagnostics, Map counter, Integer depth) {
	Map result=[
		a: node.async == true ? '1' : '0',
		di: node.disabled == true,
		tcp: (node.cancellationPolicy ?: 'c').toString(),
		tep: (node.executionPolicy ?: '').toString(),
		tsp: (node.schedulingPolicy ?: '').toString(),
		z: node.description instanceof String ? node.description : '',
		r: compileRestrictions(node.restrictions instanceof List ? (List)node.restrictions : [], "${path}/restrictions", diagnostics, counter, depth + 1),
		rop: normalizeGroupOperator(node.restrictionsOperator),
		rn: node.restrictionsNot == true
	]
	if(node.subscriptionMode && node.subscriptionMode != 'auto') result.sm=node.subscriptionMode.toString()
	return result
}


private List<Map> compileElseIf(List branches, String path, List<Map> diagnostics, Map counter, Integer depth) {
	List<Map> result=[]
	branches.eachWithIndex { branch, index ->
		if(!(branch instanceof Map)) {
			addDiagnostic(diagnostics, 'error', 'ELSE_IF_OBJECT_REQUIRED', "${path}/${index}", 'Else-if branch must be an object')
			return
		}
		result << [
			o: normalizeGroupOperator(branch.operator),
			n: branch.not == true,
			c: compileConditions(conditionListFrom((Map)branch), "${path}/${index}/conditions", diagnostics, counter, depth + 1),
			s: compileStatements(statementList((Map)branch, 'then', 'statements'), "${path}/${index}/then", diagnostics, counter, depth + 1)
		]
	}
	return result
}


private List<Map> compileCases(List cases, String path, List<Map> diagnostics, Map counter, Integer depth) {
	List<Map> result=[]
	cases.eachWithIndex { item, index ->
		if(!(item instanceof Map)) {
			addDiagnostic(diagnostics, 'error', 'CASE_OBJECT_REQUIRED', "${path}/${index}", 'Switch case must be an object')
			return
		}
		Map compiled=[
			t: item.end != null ? 'r' : 's',
			ro: compileOperand(item.value, "${path}/${index}/value", diagnostics, counter, depth + 1),
			s: compileStatements(statementList((Map)item, 'statements', 'then'), "${path}/${index}/statements", diagnostics, counter, depth + 1),
			z: item.description instanceof String ? item.description : ''
		]
		if(item.end != null) compiled.ro2=compileOperand(item.end, "${path}/${index}/end", diagnostics, counter, depth + 1)
		result << compiled
	}
	return result
}


private List<Map> compileConditions(List conditions, String path, List<Map> diagnostics, Map counter, Integer depth) {
	List<Map> result=[]
	conditions.eachWithIndex { condition, index ->
		if(condition instanceof Map) result << compileCondition((Map)condition, "${path}/${index}", diagnostics, counter, depth)
		else addDiagnostic(diagnostics, 'error', 'CONDITION_OBJECT_REQUIRED', "${path}/${index}", 'Condition must be an object')
	}
	return result.findAll { it }
}


private Map compileCondition(Map condition, String path, List<Map> diagnostics, Map counter, Integer depth) {
	counter.nodes=(counter.nodes ?: 0) + 1
	String kind=(condition.kind ?: 'condition').toString()
	if(kind == 'group') {
		Map group=[
			t: 'group',
			o: normalizeGroupOperator(condition.operator),
			n: condition.not == true,
			c: compileConditions(conditionListFrom(condition), "${path}/conditions", diagnostics, counter, depth + 1),
			z: condition.description instanceof String ? condition.description : ''
		]
		addFollowedBy(group, condition, path, diagnostics, counter, depth)
		return group
	}
	String comparison=(condition.comparison ?: condition.operator ?: '').toString()
	if(!comparison) addDiagnostic(diagnostics, 'error', 'COMPARISON_REQUIRED', "${path}/comparison", 'Comparison operator is required')
	comparison=normalizeComparison(comparison)
	Map result=[
		t: 'condition',
		lo: compileOperand(condition.left, "${path}/left", diagnostics, counter, depth + 1),
		co: comparison,
		z: condition.description instanceof String ? condition.description : '',
		ts: compileStatements(condition.onTrue instanceof List ? (List)condition.onTrue : [], "${path}/onTrue", diagnostics, counter, depth + 1),
		fs: compileStatements(condition.onFalse instanceof List ? (List)condition.onFalse : [], "${path}/onFalse", diagnostics, counter, depth + 1)
	]
	if(condition.right != null) result.ro=compileOperand(condition.right, "${path}/right", diagnostics, counter, depth + 1)
	if(condition.right2 != null) result.ro2=compileOperand(condition.right2, "${path}/right2", diagnostics, counter, depth + 1)
	if(condition.duration != null) result.to=compileDurationOperand(condition.duration, "${path}/duration", diagnostics, counter, depth + 1)
	if(condition.duration2 != null) result.to2=compileDurationOperand(condition.duration2, "${path}/duration2", diagnostics, counter, depth + 1)
	if(condition.subscriptionMode) result.sm=condition.subscriptionMode.toString()
	addFollowedBy(result, condition, path, diagnostics, counter, depth)
	return result
}


private static void warnAndedTriggers(List conditions, String operator, String path, List<Map> diagnostics) {
	// webCoRE cannot satisfy two trigger comparisons ANDed together (two events never occur at the same
	// instant). Warn so the agent uses one trigger, ORs them, or folds a state-hold into a timed trigger.
	Integer triggers=0
	for(def c in (conditions ?: [])) {
		if(c instanceof Map && TRIGGER_COMPARISONS.contains(((Map)c).co)) triggers++
	}
	if(triggers >= 2 && (operator ?: 'and') == 'and') {
		addDiagnostic(diagnostics, 'warning', 'MULTIPLE_TRIGGERS_ANDED', path, 'Multiple trigger comparisons are ANDed together; webCoRE cannot fire this because two events never happen at the same instant. Use exactly ONE trigger per if, set the group "operator" to "or", or express a state-held-for-a-duration as a SINGLE timed trigger such as "stays"/"stays_not"/"remains_below" with a "duration" (e.g. motion stays inactive for 30 seconds) instead of ANDing "changes_to" with "stays".')
	}
}


private void addFollowedBy(Map target, Map source, String path, List<Map> diagnostics, Map counter, Integer depth) {
	if(source.within != null) {
		target.wd=compileDurationOperand(source.within, "${path}/within", diagnostics, counter, depth + 1)
		target.wt=(source.followedByMode ?: 'l').toString()
	}
}


private List<Map> compileEvents(List events, String path, List<Map> diagnostics, Map counter, Integer depth) {
	List<Map> result=[]
	events.eachWithIndex { event, index ->
		if(!(event instanceof Map)) {
			addDiagnostic(diagnostics, 'error', 'EVENT_OBJECT_REQUIRED', "${path}/${index}", 'Event must be an object')
			return
		}
		Map compiled=[
			t: 'event',
			lo: compileOperand(event.source ?: event.operand, "${path}/${index}/source", diagnostics, counter, depth + 1),
			z: event.description instanceof String ? event.description : ''
		]
		if(event.subscriptionMode) compiled.sm=event.subscriptionMode.toString()
		result << compiled
	}
	return result
}


private List<Map> compileRestrictions(List restrictions, String path, List<Map> diagnostics, Map counter, Integer depth) {
	List<Map> result=[]
	restrictions.eachWithIndex { restriction, index ->
		if(!(restriction instanceof Map)) {
			addDiagnostic(diagnostics, 'error', 'RESTRICTION_OBJECT_REQUIRED', "${path}/${index}", 'Restriction must be an object')
			return
		}
		Map item=(Map)restriction
		if((item.kind ?: '').toString() == 'group') {
			result << [
				t: 'group',
				rop: normalizeGroupOperator(item.operator),
				rn: item.not == true,
				r: compileRestrictions(item.restrictions instanceof List ? (List)item.restrictions : [], "${path}/${index}/restrictions", diagnostics, counter, depth + 1),
				z: item.description instanceof String ? item.description : ''
			]
		} else {
			String comparison=(item.comparison ?: item.operator ?: '').toString()
			if(!comparison) addDiagnostic(diagnostics, 'error', 'RESTRICTION_COMPARISON_REQUIRED', "${path}/${index}/comparison", 'Restriction comparison is required')
			comparison=normalizeComparison(comparison)
			Map compiled=[
				t: 'restriction',
				lo: compileOperand(item.left, "${path}/${index}/left", diagnostics, counter, depth + 1),
				co: comparison,
				z: item.description instanceof String ? item.description : ''
			]
			if(item.right != null) compiled.ro=compileOperand(item.right, "${path}/${index}/right", diagnostics, counter, depth + 1)
			if(item.right2 != null) compiled.ro2=compileOperand(item.right2, "${path}/${index}/right2", diagnostics, counter, depth + 1)
			if(item.duration != null) compiled.to=compileDurationOperand(item.duration, "${path}/${index}/duration", diagnostics, counter, depth + 1)
			if(item.duration2 != null) compiled.to2=compileDurationOperand(item.duration2, "${path}/${index}/duration2", diagnostics, counter, depth + 1)
			result << compiled
		}
	}
	return result
}


private List<Map> compileTasks(List tasks, String path, List<Map> diagnostics, Map counter, Integer depth) {
	List<Map> result=[]
	tasks.eachWithIndex { task, index ->
		if(!(task instanceof Map)) {
			addDiagnostic(diagnostics, 'error', 'TASK_OBJECT_REQUIRED', "${path}/${index}", 'Task must be an object')
			return
		}
		String command=(task.command ?: '').toString()
		if(!command) addDiagnostic(diagnostics, 'error', 'TASK_COMMAND_REQUIRED', "${path}/${index}/command", 'Task command is required')
		List parameters=task.arguments instanceof List ? (List)task.arguments : (task.parameters instanceof List ? (List)task.parameters : [])
		Map compiled=[
			c: command,
			p: parameters.withIndex().collect { parameter, pIndex -> compileOperand(parameter, "${path}/${index}/arguments/${pIndex}", diagnostics, counter, depth + 1) },
			a: task.async == true ? '1' : '0',
			z: task.description instanceof String ? task.description : ''
		]
		if(task.custom == true) compiled.cm=true
		if(task.modes instanceof List) compiled.m=stringList(task.modes, "${path}/${index}/modes", diagnostics)
		result << compiled
	}
	return result
}


private List<Map> compileVariables(List variables, String path, List<Map> diagnostics, Map counter) {
	Set<String> names=[] as Set<String>
	List<Map> result=[]
	variables.eachWithIndex { variable, index ->
		if(!(variable instanceof Map)) {
			addDiagnostic(diagnostics, 'error', 'VARIABLE_OBJECT_REQUIRED', "${path}/${index}", 'Variable must be an object')
			return
		}
		String name=(variable.name ?: '').toString().trim()
		if(!name) addDiagnostic(diagnostics, 'error', 'VARIABLE_NAME_REQUIRED', "${path}/${index}/name", 'Variable name is required')
		else if(names.contains(name)) addDiagnostic(diagnostics, 'error', 'VARIABLE_NAME_DUPLICATE', "${path}/${index}/name", "Duplicate variable ${name}")
		names << name
		Map compiled=[
			n: name,
			t: (variable.dataType ?: 'dynamic').toString(),
			a: (variable.assignment ?: 'd').toString(),
			z: variable.description instanceof String ? variable.description : ''
		]
		if(variable.containsKey('initialValue')) {
			def initial=variable.initialValue instanceof Map ? variable.initialValue : [kind: 'constant', value: variable.initialValue, dataType: compiled.t]
			compiled.v=compileOperand(initial, "${path}/${index}/initialValue", diagnostics, counter, 2)
		}
		result << compiled
	}
	return result
}


private Map compileDurationOperand(def value, String path, List<Map> diagnostics, Map counter, Integer depth) {
	if(value instanceof Map && ((Map)value).kind && ((Map)value).kind != 'duration') return compileOperand(value, path, diagnostics, counter, depth)
	Map duration=value instanceof Map ? (Map)value : [amount: value]
	return compileOperand([kind: 'constant', value: duration.amount ?: 0, dataType: (duration.unit ?: 's').toString()], path, diagnostics, counter, depth)
}


private Map compileOperand(def value, String path, List<Map> diagnostics, Map counter, Integer depth) {
	counter.nodes=(counter.nodes ?: 0) + 1
	if(depth > MAX_SPEC_DEPTH) {
		addDiagnostic(diagnostics, 'error', 'SPEC_DEPTH_EXCEEDED', path, "Maximum nesting depth is ${MAX_SPEC_DEPTH}")
		return invalidOperand()
	}
	if(!(value instanceof Map)) value=[kind: 'constant', value: value]
	Map operand=(Map)value
	if(operand.native instanceof Map) return deepCopy((Map)operand.native)
	String kind=(operand.kind ?: '').toString()
	switch(kind) {
		case 'constant':
			String dataType=(operand.dataType ?: inferDataType(operand.value)).toString()
			def constantValue=operand.value
			return [t: 'c', c: constantValue, vt: dataType, exp: literalExpression(constantValue, dataType)]
		case 'duration':
			return compileDurationOperand(operand, path, diagnostics, counter, depth + 1)
		case 'devices':
		case 'deviceList':
			List<String> dList=operandDeviceIds(operand, "${path}/deviceIds", diagnostics)
			if(!dList) addDiagnostic(diagnostics, 'error', 'OPERAND_DEVICES_REQUIRED', "${path}/deviceIds", 'A devices operand requires at least one opaque device ID in "deviceIds".')
			return [t: 'd', d: dList]
		case 'deviceAttribute':
			List<String> devices=operandDeviceIds(operand, "${path}/deviceIds", diagnostics)
			String attribute=(operand.attribute ?: '').toString()
			if(!attribute) addDiagnostic(diagnostics, 'error', 'OPERAND_ATTRIBUTE_REQUIRED', "${path}/attribute", 'Device attribute is required')
			if(!devices) addDiagnostic(diagnostics, 'error', 'OPERAND_DEVICES_REQUIRED', "${path}/deviceIds", 'A deviceAttribute operand requires at least one opaque device ID in "deviceIds" (use the IDs from webcore.device.list).')
			return [t: 'p', d: devices, a: attribute, g: (operand.aggregation ?: 'any').toString()]
		case 'variable':
			String name=(operand.name ?: operand.variable ?: '').toString()
			if(!name) addDiagnostic(diagnostics, 'error', 'OPERAND_VARIABLE_REQUIRED', path, 'Variable name is required')
			Map variable=[t: 'x', x: name]
			if(operand.index != null) variable.xi=operand.index.toString()
			if(operand.dataType) variable.vt=operand.dataType.toString()
			return variable
		case 'argument':
			String argument=(operand.name ?: '').toString()
			if(!argument) addDiagnostic(diagnostics, 'error', 'OPERAND_ARGUMENT_REQUIRED', path, 'Argument name is required')
			return [t: 'u', u: argument]
		case 'virtualDevice':
			return [t: 'v', v: (operand.name ?: operand.id ?: '').toString()]
		case 'preset':
			return [t: 's', s: (operand.value ?: '').toString(), vt: (operand.dataType ?: 'string').toString()]
		case 'expression':
			if(!(operand.nativeExpression instanceof Map)) {
				addDiagnostic(diagnostics, 'error', 'EXPRESSION_NATIVE_TREE_REQUIRED', path, 'Initial implementation requires nativeExpression for expression operands; string expression compilation is the next implementation phase')
				return invalidOperand()
			}
			return [t: 'e', e: (operand.source ?: '').toString(), vt: (operand.dataType ?: 'dynamic').toString(), exp: deepCopy((Map)operand.nativeExpression)]
		default:
			addDiagnostic(diagnostics, 'error', 'OPERAND_KIND_UNSUPPORTED', "${path}/kind", "Unsupported operand kind: ${kind}")
			return invalidOperand()
	}
}


private static Map invalidOperand() {
	return [t: 'c', c: '', vt: 'dynamic', exp: literalExpression('', 'dynamic')]
}


private static Map literalExpression(def value, String dataType) {
	String itemType
	def itemValue=value
	switch(dataType) {
		case 'integer': itemType='integer'; itemValue=asInteger(value, 0); break
		case 'decimal':
		case 'number': itemType='decimal'; itemValue=asDecimal(value, 0.0G); break
		case 'boolean': itemType='boolean'; itemValue="${value}".toLowerCase(); break
		case 'dynamic': itemType='dynamic'; break
		default:
			if(value instanceof Integer || value instanceof Long || value instanceof Short) itemType='integer'
			else if(value instanceof Number) itemType='decimal'
			else itemType='string'
	}
	return [t: 'expression', i: [[t: itemType, v: itemValue]], str: value == null ? 'null' : value.toString()]
}


private static String inferDataType(def value) {
	if(value instanceof Boolean) return 'boolean'
	if(value instanceof Integer || value instanceof Long || value instanceof Short) return 'integer'
	if(value instanceof Number) return 'decimal'
	return 'string'
}


private static Integer asInteger(def value, Integer fallback) {
	try { return value as Integer } catch(ignored) { return fallback }
}


private static BigDecimal asDecimal(def value, BigDecimal fallback) {
	try { return value as BigDecimal } catch(ignored) { return fallback }
}


private static String normalizeGroupOperator(def value) {
	String operator=(value ?: 'and').toString().toLowerCase()
	return operator in ['and', 'or', 'followed by'] ? operator : 'and'
}


private static String normalizeComparison(String value) {
	if(!value) return value
	String key=value.trim().toLowerCase().replaceAll(/[\s\-]+/, '_')
	// Map friendly aliases to native webCoRE comparison keys (see parent comparisonsFLD). NOTE: enum/
	// string attributes (motion, switch, contact, ...) use "is"/"is_not"; "is_equal_to" is NUMERIC only.
	Map<String,String> aliases=[
		'is': 'is', 'equals': 'is', 'equal': 'is', 'equal_to': 'is', 'eq': 'is', '==': 'is', 'is_': 'is',
		'is_not': 'is_not', 'not_equal': 'is_not', 'not_equals': 'is_not', 'not_equal_to': 'is_not', 'is_not_equal_to': 'is_not', 'ne': 'is_not', '!=': 'is_not',
		'is_any_of': 'is_any_of', 'any_of': 'is_any_of', 'in': 'is_any_of',
		'is_not_any_of': 'is_not_any_of', 'not_any_of': 'is_not_any_of', 'not_in': 'is_not_any_of',
		'is_different_than': 'is_different_than', 'different': 'is_different_than',
		'greater_than': 'is_greater_than', 'gt': 'is_greater_than', '>': 'is_greater_than',
		'less_than': 'is_less_than', 'lt': 'is_less_than', '<': 'is_less_than',
		'greater_than_or_equal_to': 'is_greater_than_or_equal_to', 'gte': 'is_greater_than_or_equal_to', '>=': 'is_greater_than_or_equal_to', 'at_least': 'is_greater_than_or_equal_to',
		'less_than_or_equal_to': 'is_less_than_or_equal_to', 'lte': 'is_less_than_or_equal_to', '<=': 'is_less_than_or_equal_to', 'at_most': 'is_less_than_or_equal_to',
		'becomes': 'changes_to', 'turns': 'changes_to', 'changes_to': 'changes_to',
		'changes': 'changes', 'changes_away_from': 'changes_away_from'
	]
	// Return the alias if present; otherwise pass the key through unchanged (it may already be a valid
	// native comparison such as "is_equal_to", "changes_to", "is_greater_than", etc.).
	return aliases.containsKey(key) ? aliases[key] : (aliases.containsKey(value) ? aliases[value] : key)
}


private static List statementList(Map node, String primary, String alternate) {
	if(node[primary] instanceof List) return (List)node[primary]
	if(node[alternate] instanceof List) return (List)node[alternate]
	return []
}


private static List conditionListFrom(Map node) {
	// Accept the canonical "conditions" list plus common aliases, and allow a single condition object.
	for(String key in ['conditions', 'condition', 'if', 'when', 'triggers', 'trigger']) {
		def v=node[key]
		if(v instanceof List) return (List)v
		if(v instanceof Map) return [v]
	}
	return []
}


private static List<String> operandDeviceIds(Map operand, String path, List<Map> diagnostics) {
	// Device operands may carry their device(s) under several keys; accept a list or a single string.
	def v=null
	for(String key in ['deviceIds', 'devices', 'deviceId', 'device', 'ids', 'id']) {
		if(operand[key] != null) { v=operand[key]; break }
	}
	if(v == null) return []
	if(v instanceof String) return v ? [(String)v] : []
	return stringList(v, path, diagnostics)
}


private static List<String> stringList(def value, String path, List<Map> diagnostics) {
	if(value == null) return []
	if(!(value instanceof List)) {
		addDiagnostic(diagnostics, 'error', 'ARRAY_REQUIRED', path, 'Expected an array of strings')
		return []
	}
	List<String> result=[]
	((List)value).eachWithIndex { item, index ->
		if(item instanceof String && item) result << (String)item
		else addDiagnostic(diagnostics, 'error', 'STRING_REQUIRED', "${path}/${index}", 'Expected a non-empty string')
	}
	return result
}


private static void addDiagnostic(List<Map> diagnostics, String severity, String code, String path, String message) {
	diagnostics << [severity: severity, code: code, path: path, message: message]
}


private static Map deepCopy(Map value) {
	return (Map)new JsonSlurper().parseText(JsonOutput.toJson(value ?: [:]))
}


private static Map summarizeSpec(Map spec) {
	return [
		name: spec.name,
		description: spec.description ?: '',
		statementCount: countSemanticNodes(spec.statements),
		variableCount: spec.variables instanceof List ? spec.variables.size() : 0,
		restrictionCount: spec.restrictions instanceof List ? spec.restrictions.size() : 0
	]
}


private static Integer countSemanticNodes(def value) {
	if(value instanceof List) return ((List)value).sum(0) { countSemanticNodes(it) }
	if(value instanceof Map) return 1 + ((Map)value).values().sum(0) { countSemanticNodes(it) }
	return 0
}


private static Map pistonSpecReference() {
	return [
		version: '1',
		status: 'initial vertical slice',
		description: 'Semantic piston authoring model compiled to the native webCoRE piston AST.',
		root: [
			required: ['version', 'name', 'statements'],
			properties: ['description', 'options', 'variables', 'restrictions', 'restrictionsOperator', 'restrictionsNot']
		],
		statementKinds: ['action', 'if', 'do', 'on', 'while', 'repeat', 'for', 'each', 'every', 'switch', 'break', 'exit'],
		operandKinds: ['constant', 'duration', 'devices', 'deviceAttribute', 'variable', 'argument', 'virtualDevice', 'preset', 'expression'],
		comparisons: [
			triggers: [
				changes_to: 'Fires once when an attribute BECOMES a value (e.g. motion changes_to active). Use this for event-driven "when X happens" automations. Works for enum/string attributes.',
				changes: 'Fires whenever the attribute changes to any value.',
				changes_away_from: 'Fires when the attribute leaves a value.'
			],
			timedTriggers: [
				stays: 'Enum/string "is now and stays" a value for a duration (e.g. motion stays inactive for 30 seconds). Requires a "duration". Use this for "after X for N seconds" INSTEAD of ANDing changes_to with stays.',
				stays_not: 'Is not and stays not a value for a duration.',
				stays_unchanged: 'The attribute stays unchanged for a duration.',
				remains_below: 'Numeric value remains below a threshold for a duration.',
				remains_above: 'Numeric value remains above a threshold for a duration.'
			],
			conditionsEnum: [
				is: 'Enum/string equality (motion is active, switch is on, contact is open). Use "is" for enum attributes, NOT "is_equal_to".',
				is_not: 'Enum/string inequality.',
				is_any_of: 'Matches any value in a set.',
				is_not_any_of: 'Matches none of the values in a set.'
			],
			conditionsNumeric: [
				is_equal_to: 'Numeric equality (temperature is_equal_to 70). Numeric attributes only.',
				is_greater_than: 'Numeric greater-than.',
				is_less_than: 'Numeric less-than.',
				is_greater_than_or_equal_to: 'Numeric >=.',
				is_less_than_or_equal_to: 'Numeric <=.'
			]
		],
		grammar: [
			'One trigger per if: an "if" should contain exactly ONE trigger comparison. Never AND two triggers together (webCoRE cannot fire on two simultaneous events). To react to several events, use separate "if" statements or set the group "operator" to "or".',
			'State held for a duration = ONE timed trigger: for "turn off after motion has been inactive for 30 seconds" use a single condition with comparison "stays", value "inactive", and "duration":{"amount":30,"unit":"s"}. Do NOT combine "changes_to inactive" AND "stays inactive".',
			'Trigger + conditions: you may AND ONE trigger with additional CONDITIONS (state checks like "is"/"is_greater_than"). Only multiple TRIGGERS ANDed together is invalid.',
			'Turn-on/turn-off pairs belong in separate "if" statements, each with its own single trigger.'
		],
		notes: [
			'There is no top-level "triggers" field. Triggers are expressed as conditions inside an "if" (or "on") statement.',
			'IMPORTANT trigger vs condition: for an event-driven automation ("when the sensor detects motion, turn on the lamp") use a TRIGGER comparison like "changes_to" (e.g. motion changes_to active). A piston needs at least one trigger to run on its own.',
			'IMPORTANT comparison TYPES: enum/string attributes (motion, switch, contact, lock, presence) use "is"/"is_not"/"is_any_of". Numeric attributes (temperature, level, battery) use "is_equal_to"/"is_greater_than"/etc. Do NOT use "is_equal_to" on an enum like motion; use "is" (or the trigger "changes_to").',
			'An "action" statement requires a non-empty "devices" array of opaque device IDs and a non-empty "tasks" array. Each task has a "command" (e.g. "on", "off", "setLevel") and optional "arguments".',
			'Do NOT put "command" or "deviceId" directly on a statement. Devices go in the action\'s "devices"; commands go in "tasks".',
			'A condition uses "left" (an operand, usually a deviceAttribute), "comparison", and "right" (an operand, usually a constant). Friendly aliases such as "is"/"equals"/"becomes" are normalized ("equals" -> is, "becomes" -> changes_to).',
			'Use opaque device IDs returned by webcore.device.list.',
			'For the full comparison/expression grammar (all comparison keys by data type, durations, operands, tasks, restrictions, variables, expression functions, and grammar rules) read resource webcore://schema/grammar/v1.',
			'Expression source parsing is not yet in this initial vertical slice; expression operands require nativeExpression.'
		],
		example: [
			version: 1,
			name: 'Office lamp on motion',
			description: 'Turn on the office lamp when the office sensor detects motion.',
			statements: [[
				kind: 'if',
				conditions: [[
					kind: 'condition',
					left: [kind: 'deviceAttribute', deviceIds: [':MOTION_SENSOR_ID:'], attribute: 'motion'],
					comparison: 'changes_to',
					right: [kind: 'constant', value: 'active', dataType: 'string']
				]],
				then: [[
					kind: 'action',
					devices: [':LAMP_DEVICE_ID:'],
					tasks: [[command: 'on']]
				]]
			]]
		],
		exampleOnOff: [
			version: 1,
			name: 'Office lamp motion with delayed off',
			description: 'On when motion becomes active; off after motion stays inactive for 30 seconds. Two separate ifs, one trigger each.',
			statements: [
				[
					kind: 'if',
					conditions: [[
						kind: 'condition',
						left: [kind: 'deviceAttribute', deviceIds: [':MOTION_SENSOR_ID:'], attribute: 'motion'],
						comparison: 'changes_to',
						right: [kind: 'constant', value: 'active', dataType: 'string']
					]],
					then: [[kind: 'action', devices: [':LAMP_DEVICE_ID:'], tasks: [[command: 'on']]]]
				],
				[
					kind: 'if',
					conditions: [[
						kind: 'condition',
						left: [kind: 'deviceAttribute', deviceIds: [':MOTION_SENSOR_ID:'], attribute: 'motion'],
						comparison: 'stays',
						right: [kind: 'constant', value: 'inactive', dataType: 'string'],
						duration: [amount: 30, unit: 's']
					]],
					then: [[kind: 'action', devices: [':LAMP_DEVICE_ID:'], tasks: [[command: 'off']]]]
				]
			]
		]
	]
}


private static Map pistonGrammarReference() {
	return [
		version: '1',
		title: 'webCoRE conditional and expression grammar',
		overview: 'A webCoRE piston is a tree of STATEMENTS. Control-flow statements (if/while/repeat) hold CONDITIONS; action statements hold TASKS (commands) targeting devices. Conditions compare OPERANDS with a typed COMPARISON. A piston runs when one of its TRIGGERS fires; TRIGGER comparisons subscribe to events, plain CONDITION comparisons only test current/past state.',

		statements: [
			action: 'Run device commands. Fields: devices (opaque IDs), tasks[] (command + arguments). Optional: async, description, restrictions.',
			'if': 'Conditional branch. Fields: conditions[] (joined by operator and/or/"followed by"), not, then/statements[], else[], elseIf[]. Put ONE trigger here for event-driven logic.',
			'while': 'Loop while conditions hold. Fields: conditions[], statements[].',
			repeat: 'Loop until conditions hold. Fields: conditions[], statements[].',
			'for': 'Numeric loop. Fields: variable, start, end, step, statements[].',
			each: 'Iterate devices. Fields: variable, devices, statements[].',
			every: 'Timer. Fields: interval (duration), at (time), offset (duration), statements[].',
			'on': 'Event subscription block. Fields: events[], statements[].',
			'switch': 'Multi-branch. Fields: value (operand), cases[] (each: value/end, statements), else[].',
			'do': 'Group of statements (with optional task-control policies).',
			exit: 'Stop this execution. Field: message.',
			'break': 'Break out of the nearest loop.'
		],

		condition: [
			shape: '{ kind:"condition", left:<operand>, comparison:<key>, right:<operand?>, right2:<operand?>, duration:<duration?>, duration2:<duration?>, within:<duration?>, followedByMode:"l|f", subscriptionMode:"auto|never|always", onTrue:[stmts], onFalse:[stmts] }',
			group: '{ kind:"group", operator:"and|or|followed by", not:<bool>, conditions:[ ... ] } — nest conditions and combine with an operator.',
			operators: [ 'and', 'or', 'followed by' ],
			notes: [
				'left is usually a deviceAttribute operand; right is usually a constant matching the attribute value.',
				'Comparisons taking one parameter need "right"; range comparisons (is_inside_of_range) need "right" and "right2".',
				'Timed comparisons (stays*, was*, changed) need a "duration".',
				'"followed by" chains an event sequence; "within" bounds the follow-up time.'
			]
		],

		comparisonsByType: [
			enumString: [
				desc: 'For enum/string attributes (motion, switch, contact, lock, presence, thermostatMode, ...). Do NOT use numeric comparisons on these.',
				conditions: ['is', 'is_not', 'is_any_of', 'is_not_any_of', 'was', 'was_not', 'was_any_of', 'was_not_any_of', 'changed', 'did_not_change'],
				triggers: ['changes', 'changes_to', 'changes_away_from', 'changes_to_any_of', 'changes_away_from_any_of', 'receives', 'gets', 'gets_any', 'event_occurs'],
				timedTriggers: ['stays', 'stays_not', 'stays_any_of', 'stays_away_from', 'stays_away_from_any_of', 'stays_unchanged']
			],
			numeric: [
				desc: 'For decimal/integer attributes (temperature, level, battery, humidity, illuminance, ...).',
				conditions: ['is_equal_to', 'is_different_than', 'is_less_than', 'is_less_than_or_equal_to', 'is_greater_than', 'is_greater_than_or_equal_to', 'is_inside_of_range', 'is_outside_of_range', 'is_even', 'is_odd', 'was_equal_to', 'was_different_than', 'was_less_than', 'was_greater_than', 'was_inside_of_range', 'was_outside_of_range'],
				triggers: ['drops', 'drops_below', 'drops_to_or_below', 'rises', 'rises_above', 'rises_to_or_above', 'does_not_drop', 'does_not_rise', 'enters_range', 'exits_range', 'becomes_even', 'becomes_odd', 'remains_below', 'remains_below_or_equal_to', 'remains_above', 'remains_above_or_equal_to', 'remains_inside_of_range', 'remains_outside_of_range', 'remains_even', 'remains_odd'],
				timedTriggers: ['stays_equal_to', 'stays_different_than', 'stays_less_than', 'stays_less_than_or_equal_to', 'stays_greater_than', 'stays_greater_than_or_equal_to', 'stays_inside_of_range', 'stays_outside_of_range', 'stays_even', 'stays_odd']
			],
			time: [
				desc: 'For time/date operands (e.g. left = deviceAttribute of time, or a time constant).',
				conditions: ['is_any', 'is_before', 'is_after', 'is_between', 'is_not_between'],
				triggers: ['happens_daily_at']
			],
			presence: [ desc: 'Presence sensors.', triggers: ['arrives'] ],
			piston: [ desc: 'Piston execution events.', triggers: ['executes'] ]
		],

		durationSemantics: [
			was_family: 'was/was_* look back over the last <duration> (e.g. motion was active for the last 5 minutes).',
			stays_family: 'stays/stays_* fire when the value has held for <duration> (e.g. motion stays inactive for 30 seconds).',
			changed: 'changed/did_not_change use <duration> as the lookback window.',
			shape: 'duration operand: { amount:<number>, unit:"ms|s|m|h|d" } or { kind:"duration", value:{...}, unit:"s" }.'
		],

		operands: [
			constant: '{ kind:"constant", value:<any>, dataType:"string|integer|decimal|boolean|time|..." }',
			deviceAttribute: '{ kind:"deviceAttribute", deviceIds:[":id:"], attribute:"motion", aggregation:"any|all|avg|min|max|sum|count|first|..." } -> physical device attribute value.',
			devices: '{ kind:"devices", deviceIds:[":id:", ...] } -> a device list (for each/actions).',
			variable: '{ kind:"variable", name:"myVar", index:<opt>, dataType:<opt> } -> local ($var) variable. Use @var for global, @@var for system.',
			argument: '{ kind:"argument", name:"argName" } -> external execution argument.',
			virtualDevice: '{ kind:"virtualDevice", name:"mode|time|date|..." } -> location/system value (mode, hsmStatus, time, date, ...).',
			preset: '{ kind:"preset", value:"...", dataType:"string" } -> a preset/token value.',
			duration: '{ kind:"duration", value:<number|operand>, unit:"s|m|h|d" }',
			expression: '{ kind:"expression", nativeExpression:<compiled tree> } -> advanced value. String expression compilation is not yet supported; supply nativeExpression.'
		],

		dataTypes: ['string', 'integer', 'decimal', 'number', 'boolean', 'time', 'date', 'datetime', 'dynamic', 'enum', 'device', 'duration'],

		tasks: [
			shape: '{ command:"on|off|setLevel|setColor|...", arguments:[<operand>...], async:<bool>, custom:<bool>, modes:["Home",...], description:"" }',
			notes: [
				'Each action task targets the action statement\'s devices[]. Commands and their parameter counts come from the device\'s capabilities (see webcore.device.list includeDetails).',
				'Global/virtual commands (see builtInCommands) do NOT need a device; put them in an action with an empty devices[] (or alongside device commands).',
				'arguments is an ORDERED array of operands, one per parameter, in the exact order listed. Use constant operands for literals, deviceAttribute/variable operands for dynamic values.',
				'Common DEVICE commands (require devices[]): on, off, toggle, setLevel(level[,duration]), setColor(map), setColorTemperature(k), setHue, setSaturation, lock, unlock, open, close, push, setThermostatMode, setHeatingSetpoint, setCoolingSetpoint, refresh, setSwitch, adjustLevel, fadeLevel, flashLevel.'
			],
			taskControl: [
				cancellationPolicy: 'tcp: "c" (cancel on piston re-eval) etc.',
				executionPolicy: 'tep: task execution policy.',
				schedulingPolicy: 'tsp: task scheduling policy.'
			]
		],

		builtInCommands: [
			note: 'Device-less global/virtual commands. Provide arguments[] in this exact order as operands (usually constants). Command names are case-sensitive; there is no "sendPush" — use sendPushNotification or sendNotification.',
			notifications: [
				'sendNotification(message:string)',
				'sendPushNotification(message:string, storeInMessages:boolean=false)',
				'sendSMSNotification(message:string, phone:string, storeInMessages:boolean=false)',
				'sendEmail(recipient:email, subject:string, body:string)',
				'iftttMaker(event:string, value1:string?, value2:string?, value3:string?)'
			],
			logging: [
				'log(logType:enum[info|trace|debug|warn|error], message:string, storeInMessages:boolean=false)  // e.g. arguments: [{constant "info"},{constant "Motion detected"}]'
			],
			variablesState: [
				'setVariable(variable:string, value:dynamic)',
				'setState(state:string)',
				'parseJson(json:string)',
				'saveStateLocally(attributes, containerName:string?, onlyIfEmpty:boolean?)',
				'loadStateLocally(attributes, containerName:string?, emptyAfter:boolean?)'
			],
            timing: [
				'wait(duration)',
				'waitRandom(atLeast:duration, atMost:duration)',
				'waitForTime(time)',
				'waitForDateTime(datetime)',
				'cancelTasks()'
			],
			control: [
				'executePiston(piston, arguments?, waitForExecution:boolean?)',
				'pausePiston(piston)', 'resumePiston(piston)',
				'setLocationMode(mode)',
				'setAlarmSystemStatus(status:enum, armDelaySeconds:integer?)'
			],
			web: [
				'httpRequest(url:string, method:enum[GET|POST|PUT|DELETE|HEAD], bodyType:enum[JSON|FORM|CUSTOM], variables?, body:string?, contentType:enum?, authorizationHeader:string?)',
				'wolRequest(macAddress:string, secureCode:string?)',
				'writeToFuelStream(canister:string, streamName:string, data:dynamic, source:string?)'
			],
			tiles: [
				'setTile(index:enum[1..16], title:string, text:string, footer:string, textColor:color, backgroundColor:color, flashing:boolean)',
				'setTileText(index, text)', 'setTileTitle(index, title)', 'setTileFooter(index, footer)', 'clearTile(index)'
			]
		],

		restrictions: '{ kind:"restriction", left:<operand>, comparison:<key>, right:<operand> } or a group. Restrictions gate whether statements run (e.g. only between sunset and sunrise). Same comparison vocabulary as conditions (state comparisons; not triggers).',

		variables: [
			local: '$name (local to the piston). Declare in spec.variables[]. Set with a setVariable task.',
			global: '@name (shared across pistons); @@name (system).',
			builtins: '$now, $time, $currentEventDevice, $currentEventAttribute, $currentEventValue, $index, $device, $args, $weekDay, $hour24, ...'
		],

		expressions: [
			syntax: 'In string arguments, embed expressions in braces: "Temp is {$temperature}F". A full expression operand uses kind:"expression" with a nativeExpression tree (string parsing not yet supported by this MCP).',
			operators: ['+ - * / %', 'comparison: == != > < >= <=', 'logical: && || !', 'ternary: cond ? a : b', 'string concat via +'],
			functionCategories: [
				math: ['abs', 'ceil', 'floor', 'round', 'sqrt', 'power', 'min', 'max', 'avg', 'sum', 'median', 'random', 'randomLevel'],
				string: ['concat', 'substring', 'left', 'right', 'mid', 'replace', 'indexOf', 'length', 'upper', 'lower', 'trim', 'startsWith', 'endsWith', 'contains', 'format', 'urlEncode'],
				dateTime: ['now', 'time', 'date', 'datetime', 'addMinutes', 'addHours', 'addDays', 'formatDateTime', 'age', 'dateAdd', 'weekOfYear', 'dayOfWeek'],
				logic: ['if', 'case', 'switch', 'coalesce', 'not'],
				device: ['deviceName', 'deviceLabel', 'attributeValue', 'countDevices', 'listDevices'],
				color: ['rgb', 'hue', 'saturation', 'colorName'],
				conversion: ['int', 'decimal', 'string', 'boolean', 'json', 'jsonPath']
			],
			note: 'Function availability mirrors the webCoRE expression engine. When unsure, keep values as constants or deviceAttribute operands.'
		],

		grammarRules: [
			'A piston needs at least one TRIGGER to run automatically. Triggers live inside an if (or on) as trigger comparisons.',
			'ONE trigger per if. Never AND multiple triggers (two events never coincide -> the piston never fires). Use separate ifs or set the group operator to "or".',
			'You MAY AND one trigger with additional CONDITIONS (state checks like is / is_greater_than / restrictions).',
			'For "state held for N seconds" use a SINGLE timed trigger (stays / stays_not / remains_below ... with a duration), not changes_to ANDed with stays.',
			'Turn-on and turn-off are separate ifs, each with its own single trigger.',
			'Use enum comparisons (is/is_not/changes_to) for enum attributes and numeric comparisons for numeric attributes.',
			'Discover device IDs and attribute types with webcore.device.list (includeDetails) before authoring; always validate with webcore.piston.logic.validate before create/update.'
		],

		examplePatterns: [
			motionLighting: 'if motion changes_to active -> lamp on; (separate if) motion stays inactive for 15 minutes -> lamp off.',
			thresholdAlert: 'if temperature rises_above 80 -> notify.',
			timeWindowRestriction: 'if contact changes_to open AND (restriction: time is_between sunset and sunrise) -> turn on porch light.',
			presence: 'if presence arrives -> unlock door and turn on entry lights.'
		]
	]
}


private Map initializeResult(Map params) {
	String requested=(params.protocolVersion ?: '').toString()
	// Echo the client's requested revision so standard MCP clients (which negotiate their own spec
	// revision) accept the handshake. Fall back to a real, widely supported MCP revision only when
	// the client sends nothing usable. Never return the internal non-standard version strings.
	String selected=requested ?: '2025-06-18'
	return [
		protocolVersion: selected,
		capabilities: serverCapabilities(),
		serverInfo: serverInfo(),
		instructions: serverInstructions()
	]
}


private static Map serverCapabilities() {
	return [tools: [listChanged: false], resources: [subscribe: false, listChanged: false]]
}


private static Map serverInfo() {
	return [name: 'webcore-mcp-server', title: APP_NAME, version: APP_VERSION, description: 'Hubitat webCoRE MCP companion']
}


private static Map serverMeta() {
	return ['io.modelcontextprotocol/serverInfo': serverInfo()]
}


private static String serverInstructions() {
	return 'Discover opaque device IDs with webcore.device.list before authoring. Read resource webcore://schema/piston-spec/v1 for the PistonSpec structure and webcore://schema/grammar/v1 for the full webCoRE comparison and expression grammar. Express automations as "if" statements: for "when X happens" use a TRIGGER comparison like changes_to (motion changes_to active). Use exactly ONE trigger per if; never AND two triggers. For "after a state for N seconds" use a single timed trigger like "stays" with a "duration" (motion stays inactive for 30 seconds), not changes_to ANDed with stays. Put turn-on and turn-off in separate if statements. Enum attributes (motion/switch/contact) use is/is_not; numeric attributes use is_equal_to/is_greater_than. Validate with webcore.piston.logic.validate before creating or updating; use webcore.piston.update to edit an existing piston by pistonId.'
}


private static Map modernResult(Map data) {
	Map result=[resultType: 'complete'] + (data ?: [:])
	result._meta=serverMeta()
	return result
}


private static Map dispatchResult(def id, Map result, Integer status) {
	return [httpStatus: status, body: [jsonrpc: '2.0', id: id, result: result]]
}


private static Map dispatchError(def id, Integer code, String message, Integer status, Object data=null) {
	return [httpStatus: status, body: rpcError(id, code, message, data)]
}


private static Map rpcError(def id, Integer code, String message, Object data=null) {
	Map error=[code: code, message: message]
	if(data != null) error.data=data
	return [jsonrpc: '2.0', id: id, error: error]
}


private Boolean isModernRequest(String method, Map params) {
	if(method == 'initialize') return false
	Map meta=params._meta instanceof Map ? (Map)params._meta : [:]
	String headerVersion=requestHeader('MCP-Protocol-Version')
	// Only the explicit modern protocol (or its _meta marker) enables the stricter modern header
	// contract. Standard MCP clients send other date-based versions and must use the legacy path.
	return meta['io.modelcontextprotocol/protocolVersion'] == MODERN_PROTOCOL || headerVersion == MODERN_PROTOCOL
}


private Map validateModernHeaders(String method, Map params) {
	Map meta=params._meta instanceof Map ? (Map)params._meta : null
	if(!meta) return [code: -32020, message: 'Modern MCP requests require params._meta']
	String bodyVersion=meta['io.modelcontextprotocol/protocolVersion']?.toString()
	String headerVersion=requestHeader('MCP-Protocol-Version')
	if(!headerVersion || headerVersion != bodyVersion) return [code: -32020, message: 'MCP-Protocol-Version header does not match request metadata']
	if(headerVersion != MODERN_PROTOCOL) return [code: -32022, message: 'Unsupported protocol version', data: [supported: SUPPORTED_PROTOCOLS, requested: headerVersion]]
	String methodHeader=requestHeader('Mcp-Method')
	if(!methodHeader || methodHeader != method) return [code: -32020, message: 'Mcp-Method header does not match the JSON-RPC method']
	if(method in ['tools/call', 'resources/read']) {
		String bodyName=(method == 'tools/call' ? params.name : params.uri)?.toString()
		String nameHeader=decodeHeaderValue(requestHeader('Mcp-Name'))
		if(!nameHeader || nameHeader != bodyName) return [code: -32020, message: 'Mcp-Name header does not match the request body']
	}
	if(!(meta['io.modelcontextprotocol/clientCapabilities'] instanceof Map)) return [code: -32021, message: 'Modern MCP requests require clientCapabilities metadata', data: [requiredCapabilities: [:]]]
	return null
}


private static String decodeHeaderValue(String value) {
	if(!value) return value
	if(value.startsWith('=?base64?') && value.endsWith('?=')) {
		try {
			String encoded=value.substring(9, value.length() - 2)
			return new String(encoded.decodeBase64(), 'UTF-8')
		} catch(ignored) {
			return null
		}
	}
	return value
}


private Boolean validOrigin() {
	String origin=requestHeader('Origin')
	if(!origin) return true
	List<String> allowed=((String)(settings.allowedOrigins ?: '')).split(/[\r\n,]+/).collect { it.trim() }.findAll { it }
	return allowed.contains(origin)
}


private Boolean validBearer() {
	if(settings.requireBearer == false) return true
	String authorization=requestHeader('Authorization')
	return authorization == "Bearer ${(String)state.bearerSecret}".toString()
}


private Map checkRateLimit(Map message){
	String method=message.method?.toString()
	String toolName=message.params instanceof Map ? message.params.name?.toString():null
	Set<String> writes=['webcore.device.access.update','webcore.piston.create','webcore.piston.update','webcore.piston.execute'] as Set<String>
	String bucket=method=='tools/call' && writes.contains(toolName) ? 'write':'read'
	Integer limit=bucket=='write' ? ((settings.writeRateLimit ?: 20) as Integer):((settings.readRateLimit ?: 120) as Integer)
	Long nowMs=now()
	Long window=Math.floor(nowMs/60000.0D).toLong()
	String key="${app.id}:${bucket}".toString()
	Map record
	if(!rateLimitLockFLD.tryAcquire()) return [message:'MCP rate limiter is busy',retryAfterMs:100]
	try{
		record=(Map)rateLimitFLD[key]
		if(!record || (Long)record.window!=window) record=[window:window,count:0]
		Integer count=((Integer)record.count)+1
		record.count=count
		rateLimitFLD[key]=record
		rateLimitFLD=rateLimitFLD
	}finally{
		rateLimitLockFLD.release()
	}
	if((Integer)record.count>limit) return [message:"MCP ${bucket} rate limit exceeded",retryAfterMs:Math.max(1L,((window+1L)*60000L)-nowMs)]
	return null
}


private String requestHeader(String name) {
	Map headers=request?.headers instanceof Map ? (Map)request.headers : [:]
	def entry=headers.find { key, ignored -> key?.toString()?.equalsIgnoreCase(name) }
	if(!entry) return null
	def value=entry.value
	// Hubitat exposes header values as single-element String lists; unwrap so comparisons work.
	if(value instanceof List) value=value ? value[0] : null
	return value?.toString()
}


private def renderJson(Map body, Integer status=200) {
	String json=JsonOutput.toJson(body)
	if(json.getBytes('UTF-8').length>MAX_RESPONSE_BYTES){
		json=JsonOutput.toJson(rpcError(body?.id,-32603,'MCP response exceeds the Hubitat response budget; request a smaller page'))
		status=507
	}
	// Only gzip when the client actually advertises gzip support; otherwise a bare curl (no
	// Accept-Encoding) would receive gzipped bytes it cannot decode and appear to get an empty body.
	Boolean gz=requestHeader('Accept-Encoding')?.toLowerCase()?.contains('gzip') ?: false
	return render(contentType: 'application/json', data: json, status: status, gzipContent: gz)
}


private void logDebug(String message) {
	if(settings.mcpLogging == 'debug') log.debug "${APP_NAME}: ${message}"
}


private void logError(String message) {
	if(settings.mcpLogging != 'none') log.error "${APP_NAME}: ${message}"
}
