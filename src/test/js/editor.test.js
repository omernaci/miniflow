const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const { test } = require('node:test');
const { setImmediate } = require('node:timers/promises');
const { JSDOM } = require('jsdom');

const resources = resolve(__dirname, '../../main/resources');
const template = readFileSync(resolve(resources, 'templates/editor.html'), 'utf8');
const editorScript = readFileSync(resolve(resources, 'static/js/editor.js'), 'utf8');
const drawflowScript = readFileSync(require.resolve('drawflow'), 'utf8');
const workflowUrl = '/miniflow/api/workflows/editor-test';

function openEditor(t, workflow = {}, execution) {
    const dom = new JSDOM(template, {
        url: 'https://example.test/miniflow/workflows/editor-test/edit',
        runScripts: 'outside-only'
    });
    const { window } = dom;
    t.after(() => window.close());
    const { document } = window;
    const get = id => document.getElementById(id);
    const requests = [];

    window.MINIFLOW = {
        base: '/miniflow/',
        csrfHeader: 'X-CSRF-TOKEN',
        csrfToken: 'editor-test-token',
        workflow: {
            id: 'editor-test', name: 'Editor test', active: true,
            nodes: [{ id: 'start', type: 'trigger', params: { sample: { order: 7 } } }],
            connections: [], ...workflow
        },
        nodeTypes: [
            { type: 'trigger', label: 'Trigger', hasInput: false, outputs: ['main'] },
            { type: 'switch', label: 'Switch', hasInput: true, outputs: ['default'] },
            { type: 'log', label: 'Log', hasInput: true, outputs: ['main'],
                defaultParams: { message: 'Default message' }, fields: [{ name: 'message', kind: 'text' }] }
        ]
    };
    get('wf-name').value = window.MINIFLOW.workflow.name;
    get('wf-active').checked = window.MINIFLOW.workflow.active;
    document.querySelector('.palette-item').dataset.type = 'log';

    window.fetch = async (url, { method = 'GET', body } = {}) => {
        requests.push({ url, method, body: body === undefined ? undefined : JSON.parse(body) });
        if (method === 'GET' && url === `${workflowUrl}/last-run`) return { status: 204 };
        if (method === 'PUT' && url === workflowUrl) return { ok: true };
        if (method === 'POST' && url === `${workflowUrl}/run` && execution) {
            return { ok: true, json: async () => execution };
        }
        throw new Error(`Unexpected request: ${method} ${url}`);
    };

    window.eval(drawflowScript);
    window.eval(editorScript);

    return { document, get, requests, window };
}

test('adds a node from the palette and saves edits from the inspector', async t => {
    const { document, get, requests, window } = openEditor(t, {
        nodes: [{ id: 'log1', type: 'log', params: {} }]
    });

    document.querySelector('.palette-item').click();
    assert.equal(get('status').textContent, 'Unsaved changes');

    const node = [...document.querySelectorAll('.node-title')].find(title => title.textContent === 'log2');
    assert.ok(node, 'the new node gets a unique ID');
    node.dispatchEvent(new window.MouseEvent('mousedown', { bubbles: true }));
    assert.equal(get('node-panel').hidden, false);

    get('np-id').value = 'log1';
    get('np-apply').click();
    assert.match(get('np-error').textContent, /used by another node/);
    assert.equal(get('np-error').hidden, false);
    assert.equal(node.textContent, 'log2');

    get('np-id').value = 'audit';
    const message = get('np-form').querySelector('input[type="text"]');
    assert.equal(message.value, 'Default message');
    message.value = 'Order received';
    message.dispatchEvent(new window.Event('input', { bubbles: true }));
    assert.equal(get('np-error').hidden, true);

    get('btn-save').click();
    await setImmediate();

    const save = requests.find(request => request.method === 'PUT');
    assert.ok(save, 'saving sends the workflow to the API');
    assert.equal(save.url, workflowUrl);
    assert.deepEqual(save.body.nodes.map(({ id, type, params }) => ({ id, type, params })), [
        { id: 'log1', type: 'log', params: {} },
        { id: 'audit', type: 'log', params: { message: 'Order received' } }
    ]);
    assert.equal(get('status').textContent, 'Saved');
});

test('keeps switch connections by branch name when cases change', async t => {
    const { document, get, requests, window } = openEditor(t, {
        nodes: [
            { id: 'route', type: 'switch', params: { cases: ['first', 'second'] }, onError: 'branch' },
            { id: 'first-log', type: 'log', params: {} },
            { id: 'second-log', type: 'log', params: {} },
            { id: 'error-log', type: 'log', params: {} }
        ],
        connections: [
            { from: 'route', to: 'first-log', branch: 'first' },
            { from: 'route', to: 'second-log', branch: 'second' },
            { from: 'route', to: 'error-log', branch: 'error' }
        ]
    });
    const route = document.querySelector('.drawflow-node.type-switch');
    const labels = () => [...route.querySelectorAll('.output')].map(output => output.dataset.label);
    assert.deepEqual(labels(), ['first', 'second', 'default', 'error']);

    route.dispatchEvent(new window.MouseEvent('mousedown', { bubbles: true }));
    get('np-params').value = '{"cases":["second"]}';
    get('np-apply').click();
    assert.deepEqual(labels(), ['second', 'default', 'error']);

    get('btn-save').click();
    await setImmediate();

    const save = requests.find(request => request.method === 'PUT');
    assert.ok(save, 'saving sends the workflow to the API');
    assert.deepEqual(save.body.connections, [
        { from: 'route', to: 'second-log', branch: 'second' },
        { from: 'route', to: 'error-log', branch: 'error' }
    ]);
});

test('validates trigger data, saves the workflow, and renders the test run', async t => {
    const { document, get, requests } = openEditor(t, {}, {
        id: 'run-1', status: 'SUCCESS', durationMs: 12,
        steps: [{ nodeId: 'start', status: 'SUCCESS', durationMs: 12, output: { order: 42 } }]
    });
    assert.deepEqual(JSON.parse(get('test-data').value), { order: 7 });

    get('test-data').value = '{';
    get('btn-run').click();
    assert.equal(get('status').textContent, 'Test data is not valid JSON');
    assert.deepEqual(requests.map(request => request.method), ['GET']);

    get('test-data').value = JSON.stringify({ order: 42 });
    get('btn-run').click();
    assert.equal(get('btn-run').disabled, true);
    await setImmediate();

    assert.deepEqual(requests.map(request => request.method), ['GET', 'PUT', 'POST']);
    assert.deepEqual(requests[2], { url: `${workflowUrl}/run`, method: 'POST', body: { order: 42 } });
    assert.equal(get('run-panel').hidden, false);
    assert.equal(get('run-badge').textContent, 'Success');
    assert.equal(get('run-steps').querySelector('strong').textContent, 'start');
    assert.equal(get('run-link').getAttribute('href'), '/miniflow/executions/run-1');
    assert.ok(document.querySelector('.drawflow-node.type-trigger.run-ok'));
    assert.equal(get('btn-run').disabled, false);
});
