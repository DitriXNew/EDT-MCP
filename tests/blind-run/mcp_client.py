"""Minimal MCP client for a blind run by an agent without a native MCP client.

Usage:
  python mcp_client.py [--port N] list                 - the server's instructions, then tool names with descriptions
  python mcp_client.py [--port N] schema <tool>        - full description and input schema of one tool
  python mcp_client.py [--port N] call <tool> <file>   - call a tool; <file> holds the JSON arguments ({} for none)

The port defaults to EDT_MCP_PORT, else 8765.
"""
import json
import os
import sys
import urllib.request

DEFAULT_PORT = 8765


def post(port, body, sid=None):
    headers = {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'}
    if sid:
        headers['Mcp-Session-Id'] = sid
    request = urllib.request.Request('http://127.0.0.1:%d/mcp' % port, json.dumps(body).encode(), headers)
    with urllib.request.urlopen(request, timeout=300) as response:
        text = response.read().decode('utf-8')
        session = response.headers.get('Mcp-Session-Id')
    if 'data:' in text[:200]:
        text = [line[5:].strip() for line in text.splitlines() if line.startswith('data:')][-1]
    return session, (json.loads(text) if text.strip() else None)


def parse_port(argv):
    """Removes a leading --port N (or --port=N) from argv and returns the port."""
    port = int(os.environ.get('EDT_MCP_PORT') or DEFAULT_PORT)
    if argv and argv[0].startswith('--port'):
        value = argv[0].split('=', 1)[1] if '=' in argv[0] else (argv[1] if len(argv) > 1 else '')
        del argv[:1 if '=' in argv[0] else 2]
        port = int(value)
    return port


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    argv = sys.argv[1:]
    port = parse_port(argv)
    if not argv or argv[0] not in ('list', 'schema', 'call') or (argv[0] != 'list' and len(argv) < 2) \
            or (argv[0] == 'call' and len(argv) < 3):
        print(__doc__)
        return
    sid, init = post(port, {'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {
        'protocolVersion': '2025-06-18', 'capabilities': {}, 'clientInfo': {'name': 'agent', 'version': '1'}}})
    post(port, {'jsonrpc': '2.0', 'method': 'notifications/initialized'}, sid)
    command = argv[0]
    if command in ('list', 'schema'):
        _, reply = post(port, {'jsonrpc': '2.0', 'id': 2, 'method': 'tools/list'}, sid)
        instructions = ((init or {}).get('result') or {}).get('instructions')
        if command == 'list' and instructions:
            # A native MCP client hands these to the model on connect; a shell agent sees them only here.
            print('SERVER INSTRUCTIONS:', instructions)
            print()
        for tool in reply['result']['tools']:
            if command == 'list':
                print('- %s: %s' % (tool['name'], tool['description']))
            elif tool['name'] == argv[1]:
                print(json.dumps(tool, ensure_ascii=False, indent=1))
        return
    with open(argv[2], encoding='utf-8') as arguments_file:
        arguments = json.load(arguments_file)
    _, reply = post(port, {'jsonrpc': '2.0', 'id': 3, 'method': 'tools/call',
                           'params': {'name': argv[1], 'arguments': arguments}}, sid)
    if reply is None:
        print('(empty response)')
        return
    if 'error' in reply:
        print('PROTOCOL ERROR:', json.dumps(reply['error'], ensure_ascii=False))
        return
    result = reply['result']
    print('isError:', result.get('isError', False))
    for content in result.get('content', []):
        if content.get('type') == 'text':
            print(content['text'])
        elif content.get('type') == 'resource':
            print(content['resource'].get('text', ''))
        else:
            print('[' + content.get('type', '?') + ' content]')
    if result.get('structuredContent') is not None:
        print('structuredContent:', json.dumps(result['structuredContent'], ensure_ascii=False)[:6000])


if __name__ == '__main__':
    main()
