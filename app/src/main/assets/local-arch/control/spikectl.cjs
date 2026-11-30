#!/usr/bin/env node
'use strict';

const fs = require('node:fs');
const net = require('node:net');

const help = `spikectl — manage Terminal Spike from this phone's Local Arch Linux

Enable agent access in the app: Settings > Local Arch Linux.
Authorization lasts until the app process exits. App lock blocks settings access.
All responses are JSON. A failed request exits nonzero. No command executes snippets.

  Phone folders: grant local folders under Settings > Local Arch Linux.
  spikectl files folders
  spikectl files largest --folder FOLDER [--limit 20]
  spikectl files list --folder FOLDER [--id DIRECTORY_ID] [--offset NEXT_OFFSET]
  spikectl files read --folder FOLDER --id FILE_ID --offset BYTE_OFFSET
  spikectl files delete --folder FOLDER --id FILE_ID --bytes BYTES --modified TIMESTAMP
  List each page and subdirectory for a full inventory. Read returns base64 chunks.
  Delete permanently removes one listed file. Folder grants are separate from settings access.

  spikectl status
  spikectl capabilities
  Button colours: appearance update --json '{"revision":NUMBER,"buttonColors":{"ai_agents":"#6750A4"}}'
  Uses keyboard action codes; preserves active modifier indicators. Map replaces all overrides.
  spikectl appearance get
  spikectl appearance update --revision NUMBER
      [--theme-mode system|light|dark] [--dynamic-color-enabled true|false]
      [--accent-preset mint|blue|violet|amber|coral]
      [--input-keyboard-layout 'enter,toggle,escape,shift_left,arrow_up,arrow_down,input']
      [--input-buttons-on-right true|false] [--voice-input-enabled true|false]
  Input-bar layout is a comma-separated string, distinct from keyboard update's deck.
  Exactly one input field and at least one toggle are required; up to eight buttons.
  Tokens before input go left; tokens after it go right. Each side fills columns
  top-to-bottom, two buttons per column. Use capabilities.inputKeyboardTokens.
  Duplicates are allowed. An empty layout restores the default enter/toggle pair;
  input-buttons-on-right selects its side only when the layout is empty.
  spikectl terminal list
  spikectl terminal get --id UUID
  spikectl terminal update --id UUID --revision NUMBER
      [--theme-id ID] [--font-id ID] [--font-size-sp NUMBER]
      [--line-height-multiplier NUMBER] [--letter-spacing-em NUMBER]
      [--bold-rendering-enabled true|false] [--ligatures-enabled true|false]
      [--pinch-zoom-enabled true|false] [--cursor-style block|underline|beam]
      [--cursor-blink-enabled true|false]
  spikectl themes list
  spikectl themes get --id ID
  spikectl themes add --name NAME [--base ID] [palette fields below]
  spikectl themes update --id UUID --revision NUMBER [--name NAME]
      [--foreground '#RRGGBB'] [--background '#RRGGBB']
      [--cursor '#RRGGBB'] [--selection '#RRGGBB']
      [--ansi16 '#RRGGBB,...'] [--bold-uses-bright-colours true|false]
  spikectl fonts list

Built-in palettes are read-only. themes add clones base (default: current),
preserving unspecified colours. Select the returned ID with terminal update.
Fonts must already be bundled or imported through the app; arbitrary paths and
font downloads are not supported. App theme mode and terminal palette are separate.

  spikectl snippets list
  spikectl snippets get --id UUID
  spikectl snippets add --name NAME --command TEXT [--group TEXT]
                       [--append-enter true|false] [--tap-action insert|send_immediately]
                       [--is-favorite true|false]
  spikectl snippets update --id UUID --revision NUMBER [same fields as add]
  spikectl snippets delete --id UUID --revision NUMBER
  spikectl keyboard list
  spikectl keyboard get --id UUID
  spikectl keyboard update --id UUID --revision NUMBER
      [--actions 'escape,tab,enter,newline,chord:ctrl+alt+up']
      [--layout CODE] [--modifier-behavior CODE] [--input-mode raw|text]
      [--haptic-feedback-enabled true|false] [--key-repeat-enabled true|false]
      [--tmux-prefix C-b]
  spikectl credentials list
  spikectl connections list
  spikectl connections get --id UUID
  spikectl connections add --name NAME --hostname HOST --username USER
      [--port NUMBER] [--protocol ssh|mosh] [--credential-id UUID]
      [--terminal-profile-id UUID] [--keyboard-profile-id UUID]
      [--is-favorite true|false] [--group TEXT] [--tag TEXT]
  spikectl connections update --id UUID --revision NUMBER [same fields as add]

New connections default to SSH port 22 and prompt for a password when connecting.
Use credentials list to select existing authentication by ID (no secrets exposed).
An empty credential-id selects a new password prompt; empty profile IDs inherit
the defaults. Empty group/tag clears them. Connection edits apply on next connect.

  spikectl forwards list --connection UUID
  spikectl forwards add --connection UUID --revision NUMBER
      --listen-port NUMBER --destination-port NUMBER
      [--direction local|remote] [--bind-address 127.0.0.1|::1]
      [--destination-host HOST] [--enabled true|false]
  spikectl forwards remove --connection UUID --revision NUMBER --index NUMBER

Updates/deletes require the revision returned by the latest read. CONFLICT means
read again and reconsider the edit. Forward indexes start at 1; rules take effect
on the next connection, and this tool never reconnects a running terminal.
Use capabilities for built-in keyboard codes. Chords use chord:ctrl+alt+up syntax.
The actions option replaces the whole deck;
preserve existing keys unless asked to remove them. For complex/multiline values,
replace flags with --json '{...}' or --json-file PATH (camelCase property names).
--json-file - reads JSON from stdin. Never edit the app database/settings files.
`;

function parse(args) {
  if (!args.length || args.includes('--help') || args[0] === 'help') return null;
  let method = args.shift();
  if (['files', 'appearance', 'terminal', 'themes', 'fonts', 'snippets', 'keyboard', 'connections', 'credentials', 'forwards'].includes(method)) {
    if (!args.length || args[0].startsWith('--')) throw new Error('Missing subcommand.');
    method += '.' + args.shift();
  }
  let params = {};
  const integers = new Set(['limit', 'offset', 'bytes', 'modified', 'revision', 'port', 'listenPort', 'destinationPort', 'index']);
  const numbers = new Set(['fontSizeSp', 'lineHeightMultiplier', 'letterSpacingEm']);
  const booleans = new Set(['appendEnter', 'isFavorite', 'hapticFeedbackEnabled', 'keyRepeatEnabled', 'enabled',
    'inputButtonsOnRight', 'voiceInputEnabled', 'dynamicColorEnabled', 'boldRenderingEnabled', 'ligaturesEnabled', 'pinchZoomEnabled', 'cursorBlinkEnabled', 'boldUsesBrightColours']);
  const seen = new Set();
  while (args.length) {
    const flag = args.shift();
    if (!/^--[a-z][a-z0-9-]*$/.test(flag) || !args.length) throw new Error('Expected --field VALUE.');
    if (seen.has(flag)) throw new Error('Duplicate flag.');
    seen.add(flag);
    const value = args.shift();
    if (flag === '--json' || flag === '--json-file') {
      if (seen.size !== 1 || args.length) throw new Error('JSON input cannot be mixed with field flags.');
      params = JSON.parse(flag === '--json' ? value : fs.readFileSync(value === '-' ? 0 : value, 'utf8'));
      if (!params || Array.isArray(params) || typeof params !== 'object') throw new Error('Expected a JSON object.');
      break;
    }
    const key = flag.slice(2).replace(/-([a-z])/g, (_, letter) => letter.toUpperCase());
    if (integers.has(key)) {
      if (!/^\d+$/.test(value) || !Number.isSafeInteger(Number(value))) throw new Error('Expected a safe nonnegative integer.');
      params[key] = Number(value);
    } else if (numbers.has(key)) {
      if (!/^-?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(value) || !Number.isFinite(Number(value))) {
        throw new Error('Expected a finite number.');
      }
      params[key] = Number(value);
    } else if (booleans.has(key)) {
      if (!['true', 'false'].includes(value)) throw new Error('Expected true or false.');
      params[key] = value === 'true';
    } else if (key === 'actions' || key === 'ansi16') params[key] = value.split(',');
    else params[key] = value;
  }
  return { api: 1, method, params };
}

async function largest(params, call) {
  const { folder, limit = 20 } = params;
  if (typeof folder !== 'string' || !folder || !Number.isInteger(limit) || limit < 1 || limit > 1000 ||
      Object.keys(params).some(key => !['folder', 'limit'].includes(key))) {
    throw new Error('Expected --folder FOLDER and optionally --limit 1..1000.');
  }
  const directories = [folder];
  const top = [];
  let files = 0;
  while (directories.length) {
    const id = directories.pop();
    let offset = 0;
    do {
      const response = await call({ api: 1, method: 'files.list', params: { folder, id, offset } });
      if (!response.ok) return response;
      for (const entry of response.result.entries) {
        if (entry.type === 'vnd.android.document/directory') directories.push(entry.id);
        else {
          files++;
          if (entry.bytes !== null) top.push(entry);
        }
      }
      top.sort((a, b) => b.bytes - a.bytes || a.id.localeCompare(b.id));
      top.splice(limit);
      offset = response.result.nextOffset;
    } while (offset !== undefined);
  }
  return { api: 1, ok: true, result: { folder, files, largest: top } };
}

function callSocket(address, request) {
  const bytes = Buffer.from(JSON.stringify(request) + '\n');
  if (bytes.length - 1 > 64 * 1024) throw new Error('Request exceeds 64 KiB.');
  return new Promise((resolve, reject) => {
    const socket = net.createConnection({ path: '\0' + address });
    const chunks = [];
    let size = 0;
    function fail() {
      socket.destroy();
      reject(new Error('Cannot reach the app. Open a new Local Arch tab.'));
    }
    socket.setTimeout(18000, fail);
    socket.on('error', fail);
    socket.on('connect', () => socket.write(bytes));
    socket.on('data', chunk => {
      size += chunk.length;
      if (size > 1024 * 1024 + 1) return fail();
      const newline = chunk.indexOf(10);
      chunks.push(newline < 0 ? chunk : chunk.subarray(0, newline));
      if (newline < 0) return;
      try {
        const response = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        if (response.api !== 1 || typeof response.ok !== 'boolean') return fail();
        resolve(response);
        socket.destroy();
      } catch (_) { fail(); }
    });
    socket.on('end', fail);
  });
}

async function main(args) {
  try {
    const request = parse(args);
    if (!request) { process.stdout.write(help); return; }
    const config = JSON.parse(fs.readFileSync('/etc/terminal-spike/control.json', 'utf8'));
    if (config.api !== 1 || typeof config.abstractSocket !== 'string' || !/^terminal-spike-[0-9]+-[a-f0-9-]+$/.test(config.abstractSocket)) {
      throw new Error('Invalid local endpoint. Open a new Local Arch tab to refresh the tools.');
    }
    const call = value => callSocket(config.abstractSocket, value);
    const response = request.method === 'files.largest' ? await largest(request.params, call) : await call(request);
    process.stdout.write(JSON.stringify(response, null, 2) + '\n');
    process.exitCode = response.ok ? 0 : 1;
  } catch (error) {
    process.stderr.write('spikectl: ' + error.message + '\nUse spikectl --help.\n');
    process.exitCode = 2;
  }
}

if (require.main === module) main(process.argv.slice(2));
module.exports = { parse, largest };
