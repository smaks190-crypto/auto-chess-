"""Exercise the bundled WebView UI in Chromium (requires Python Playwright)."""

import os
from pathlib import Path
from playwright.sync_api import sync_playwright

source = Path(__file__).resolve().parents[1].joinpath('app/src/main/assets/obsidian/index.html').read_text()
with sync_playwright() as playwright:
    browser = playwright.chromium.launch(executable_path=os.environ.get('CHROMIUM_PATH'), args=['--no-sandbox'])
    page = browser.new_page(viewport={'width': 412, 'height': 892}, has_touch=True, is_mobile=True, bypass_csp=True)
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.set_content(source)
    page.evaluate("""() => {
      const channel = new MessageChannel();
      window.commands = [];
      channel.port2.onmessage = event => commands.push(JSON.parse(event.data));
      window.postMessage('nox-init', '*', [channel.port1]);
      window.chatState = (id, extra={}) => channel.port2.postMessage(JSON.stringify({
        type:'state', connected:true, chatId:id, chatTitle:'Тест '+id, busy:false,
        modelIndex:0, effort:0, turns:[], ...extra
      }));
    }""")
    page.evaluate("chatState('1')")
    page.wait_for_function("document.querySelector('#pageTitle').textContent === 'Тест 1'")
    page.locator('#prompt').fill('Черновик')
    page.locator('#historyAccess').click()
    page.wait_for_function("commands.some(command => command.op === 'chat_history')")
    page.evaluate("chatState('2')")
    page.wait_for_function("document.querySelector('#prompt').value === ''")
    page.locator('#prompt').fill('Другой')
    page.evaluate("chatState('1')")
    page.wait_for_function("document.querySelector('#prompt').value === 'Черновик'")
    page.locator('#composerTools summary').click()
    page.locator('#effortBtn').click()
    page.get_by_text('Qwen 3.5 2B', exact=True).last.click()
    page.locator('#cancelChoice').click()
    assert not page.evaluate("commands.some(command => command.op === 'choice')")
    page.locator('[data-tab=settings]').click()
    page.locator('#effortSettings').click()
    page.locator('#effortChoices').get_by_text('Глубоко').click()
    page.locator('#applyChoice').click()
    page.wait_for_function("commands.some(command => command.op === 'choice' && command.model === 0 && command.effort === 3)")
    page.evaluate("chatState('1', {tasks:[{title:'Открыть калькулятор',detail:'Калькулятор открыт',state:'verified'}]})")
    page.locator('[data-tab=actions]').click()
    page.get_by_text('Калькулятор открыт', exact=True).wait_for()
    page.locator('[data-filter=failed]').click()
    page.get_by_text('Нет действий с таким статусом.').wait_for()
    assert not errors, errors
    print('WebView regression passed')
