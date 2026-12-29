import {chromium,expect} from '@playwright/test';

// WB-26/WB-27 (AT-39/AT-40) browser journey: categorized palette, part insertion, Groovy tab conversion, refusal and Undo.
const launch=process.env.WORKBENCH_TEST_URL,root=process.env.WORKBENCH_PROJECT_ROOT,channel=process.env.WORKBENCH_BROWSER||'chrome';
if(!launch||!root)throw new Error('M8 smoke requires launch URL and fixture root');
const browser=await chromium.launch({channel,headless:true});
try{
  const page=await browser.newPage({viewport:{width:1440,height:1000}}),errors=[];
  page.on('pageerror',error=>errors.push(error.message));page.on('console',message=>{if(message.type()==='error')errors.push(message.text())});
  await page.goto(launch);await expect(page.locator('#status')).toHaveText('Connected locally');

  // First thing a new user can do: no project, no name. Paste Groovy and see blocks.
  await expect(page.locator('#blockly-editor')).toBeVisible();await expect(page.locator('#changes-panel')).toBeHidden();
  await page.getByRole('tab',{name:'Groovy'}).click();
  await expect(page.locator('#groovy-status')).toContainText('Type or paste a Groovy workflow');await expect(page.locator('#groovy-editor')).toBeFocused();
  // The README example, verbatim: an event-started step that calls a registered listener.
  await page.locator('#groovy-editor').fill(`workflow("employee-onboarding") {
    version "1.0.0"
    correlateBy "employeeId"
    start when: "onboarding.started"

    step("requestTaxForm") {
        on "onboarding.started"
        run { event, context ->
            context.listener("taxFormListener").request(event)
        }
        then waitFor "tax_form.completed", goTo: "completed"
    }

    end("completed")
}`);
  await page.getByRole('button',{name:'Apply to blocks'}).click();
  await expect(page.getByRole('tab',{name:'Blocks'})).toHaveAttribute('aria-selected','true');
  expect(await page.evaluate(()=>window.JWorkflowWorkbench.workspace.getAllBlocks(false).map(b=>b.type).sort())).toEqual(['workflow_end','workflow_start','workflow_step']);
  expect(await page.evaluate(()=>window.JWorkflowWorkbench.workspace.getAllBlocks(false).find(b=>b.type==='workflow_step').getFieldValue('LISTENER'))).toBe('taxFormListener');
  await expect(page.locator('#workflow-name')).toHaveValue('employee-onboarding');await expect(page.locator('#workflow-version')).toHaveValue('1.0.0');
  await expect(page.locator('#save-status')).toContainText('Choose a project folder to save it');
  // Saving without a project explains what is needed instead of failing silently.
  await page.getByRole('button',{name:'Save',exact:true}).click();await expect(page.locator('#save-status')).toContainText('Choose a project folder (at the top) to save');
  await page.getByRole('tab',{name:'Groovy'}).click();await expect(page.locator('#groovy-editor')).toHaveValue(/context\.listener\('taxFormListener'\)\.request\(event\)/);await page.getByRole('tab',{name:'Blocks'}).click();
  // Undo returns to the empty editor; the rest of the journey starts from there with a project.
  await page.getByRole('button',{name:'Undo'}).click();
  expect(await page.evaluate(()=>window.JWorkflowWorkbench.workspace.getAllBlocks(false).length)).toBe(0);
  await page.locator('#workflow-name').fill('');await page.locator('#engine-id').fill('');

  await page.locator('#project-root').fill(root);await page.getByRole('button',{name:'Confirm project'}).click();
  await expect(page.locator('#build-system')).toHaveText('Maven');
  await page.locator('#java-package').fill('sample.workflow');await page.getByRole('button',{name:'Confirm packages and output'}).click();
  await page.locator('#workflow-name').fill('Approval flow');await page.locator('#workflow-version').fill('1.0.0');

  // Palette: every category offers its blocks, with containers pre-filled.
  const flyout=async name=>{await page.locator('.blocklyToolboxCategory').filter({hasText:new RegExp(`^${name}$`)}).first().click();
    return page.evaluate(()=>window.JWorkflowWorkbench.workspace.getToolbox().getFlyout().getWorkspace().getTopBlocks(false).map(b=>b.type))};
  expect(await flyout('Flow')).toEqual(['workflow_start','workflow_step','workflow_wait','workflow_end']);
  expect(await flyout('Decisions')).toEqual(['workflow_gateway','gateway_when','condition_compare','condition_predicate','workflow_branch','workflow_loop']);
  expect(await flyout('Parallel')).toEqual(['workflow_fork','fork_branch','fork_join']);
  expect(await flyout('Options')).toEqual(['option_retry','option_timeout']);
  expect(await flyout('Sub-workflow')).toEqual(['workflow_subworkflow','subworkflow_input']);
  await page.keyboard.press('Escape');

  // Keyboard insertion: a Timeout part goes into the selected step's options.
  const insert=async type=>{await page.locator('#insert-type').selectOption(type);await page.getByRole('button',{name:'Insert',exact:true}).click()};
  await insert('workflow_start');await page.locator('#inspector-field-START').fill('review');await page.locator('#inspector-field-START').press('Tab');
  await insert('workflow_step');await page.locator('#inspector-field-NAME').fill('review');await page.locator('#inspector-field-NAME').press('Tab');
  await insert('option_timeout');
  expect(await page.evaluate(()=>{const ws=window.JWorkflowWorkbench.workspace;const t=ws.getAllBlocks(false).find(b=>b.type==='option_timeout');return t.getSurroundParent()?.type+'/'+t.getParent()?.getInputWithBlock(t)?.name})).toBe('workflow_step/OPTIONS');

  // Build the rest through the Groovy tab: the canonical text appears for the unsaved blocks.
  await page.evaluate(()=>{const ws=window.JWorkflowWorkbench.workspace;const step=ws.getAllBlocks(false).find(b=>b.type==='workflow_step');step.setFieldValue('OrderCommand','ACTION');step.setFieldValue('done','SUCCESS');ws.getAllBlocks(false).find(b=>b.type==='option_timeout').setFieldValue('done','TARGET');
    const end=ws.newBlock('workflow_end','end-done');end.setFieldValue('done','NAME');end.initSvg();end.render();step.nextConnection.connect(end.previousConnection)});
  await page.getByRole('tab',{name:'Groovy'}).click();
  await expect(page.getByRole('tab',{name:'Groovy'})).toHaveAttribute('aria-selected','true');
  const editor=page.locator('#groovy-editor');await expect(editor).toHaveValue(/timeout 'PT5M', goTo: 'done'/);
  await expect(editor).not.toHaveAttribute('readonly','');
  const before=await page.evaluate(()=>Blockly.serialization.workspaces.save(window.JWorkflowWorkbench.workspace));
  const original=await editor.inputValue();
  const edited=original.replace("onSuccess goTo: 'done'","onSuccess goTo: 'approval'").replace("  end('done')",
    "  waitFor('approval') {\n    event 'approval.granted'\n    then goTo: 'route'\n  }\n  gateway('route', type: 'exclusive') {\n    when variable: 'amount', gt: 100, goTo: 'done'\n    when predicate: 'isVip', goTo: 'vip'\n    otherwise goTo: 'rejected'\n  }\n  end('done')\n  end('vip')\n  end('rejected')");
  await editor.fill(edited);
  // Unapplied Groovy edits cannot be saved.
  await page.getByRole('button',{name:'Save',exact:true}).click();await expect(page.locator('#save-status')).toContainText('Apply or discard your Groovy edits first');
  await page.getByRole('button',{name:'Apply to blocks'}).click();
  await expect(page.getByRole('tab',{name:'Blocks'})).toHaveAttribute('aria-selected','true');
  await expect(page.locator('#save-status')).toContainText('Groovy converted into blocks as one change');
  const types=await page.evaluate(()=>window.JWorkflowWorkbench.workspace.getAllBlocks(true).map(b=>b.type));
  expect(types).toEqual(expect.arrayContaining(['workflow_wait','workflow_gateway','gateway_when','condition_compare','condition_predicate','option_timeout']));
  expect(await page.evaluate(()=>!!window.JWorkflowWorkbench.workspace.getBlockById('end-done'))).toBe(true);
  // One Undo restores the blocks exactly as they were before the conversion.
  await page.getByRole('button',{name:'Undo'}).click();
  expect(await page.evaluate(()=>Blockly.serialization.workspaces.save(window.JWorkflowWorkbench.workspace))).toEqual(before);
  await page.getByRole('button',{name:'Redo'}).click();
  expect(await page.evaluate(()=>window.JWorkflowWorkbench.workspace.getAllBlocks(false).some(b=>b.type==='workflow_wait'))).toBe(true);

  // Unsupported Groovy is refused with a line number and the blocks stay unchanged; Discard returns to Blocks.
  const converted=await page.evaluate(()=>Blockly.serialization.workspaces.save(window.JWorkflowWorkbench.workspace));
  await page.getByRole('tab',{name:'Groovy'}).click();await expect(editor).toHaveValue(/waitFor\('approval'\)/);
  const withRun=(await editor.inputValue()).replace("gt: 100,","contains: [1, 2],");
  await editor.fill(withRun);await page.getByRole('button',{name:'Apply to blocks'}).click();
  await expect(page.locator('#groovy-problems .problem')).toContainText('VALUE_UNSUPPORTED');await expect(page.locator('#groovy-problems .problem')).toContainText(/line \d+/);
  await expect(page.locator('#groovy-status')).toContainText('Not converted');
  await editor.fill(withRun.replace("type: 'exclusive'","type: 'parallel'"));await page.getByRole('button',{name:'Apply to blocks'}).click();
  await expect(page.locator('#groovy-status')).toContainText('Not converted');
  expect(await page.evaluate(()=>Blockly.serialization.workspaces.save(window.JWorkflowWorkbench.workspace))).toEqual(converted);
  await page.getByRole('button',{name:'Discard Groovy edits'}).click();await expect(page.getByRole('tab',{name:'Blocks'})).toHaveAttribute('aria-selected','true');
  expect(await page.evaluate(()=>Blockly.serialization.workspaces.save(window.JWorkflowWorkbench.workspace))).toEqual(converted);

  // Incomplete blocks: the Groovy tab lists the problems, stays editable and says applied Groovy replaces the blocks.
  await page.evaluate(()=>window.JWorkflowWorkbench.workspace.getAllBlocks(false).find(b=>b.type==='workflow_wait').setFieldValue('','EVENT'));
  await page.getByRole('tab',{name:'Groovy'}).click();await expect(page.locator('#groovy-problems')).toContainText('EVENT_REQUIRED');
  await expect(editor).not.toHaveAttribute('readonly','');await expect(page.locator('#groovy-status')).toContainText('It has problems');await expect(editor).toHaveValue(/event ''/);
  await page.getByRole('tab',{name:'Blocks'}).click();await page.getByRole('button',{name:'Undo'}).click();

  // Arrow keys move between the tabs; Generate works on the converted blocks.
  await page.getByRole('tab',{name:'Blocks'}).focus();await page.keyboard.press('ArrowRight');await expect(page.getByRole('tab',{name:'Groovy'})).toBeFocused();
  await expect(editor).toHaveValue(/event 'approval.granted'/);await page.keyboard.press('ArrowLeft');
  await expect(page.getByRole('tab',{name:'Blocks'})).toHaveAttribute('aria-selected','true');
  await page.getByRole('button',{name:'Generate'}).click();await expect(page.locator('#preview-state')).toHaveText('Ready');
  await expect(page.locator('#groovy-preview')).toContainText("waitFor('approval')");
  await expect(page.locator('#integration-plan')).toContainText('Predicate `isVip`');
  expect(errors).toEqual([]);
  console.log(`M8 ${channel} journey passed: paste Groovy with no project, palette categories, part insertion, Groovy conversion with one-step Undo, refusals, incomplete-block view, Generate.`);
}finally{await browser.close()}
