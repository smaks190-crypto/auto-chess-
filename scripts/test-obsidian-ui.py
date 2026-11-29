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
      window.assistantEvent = message => channel.port2.postMessage(JSON.stringify(message));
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
    page.evaluate("chatState('1', {attached:true})")
    page.locator('#attachmentChip').wait_for()
    page.locator('#historyAccess').click()
    page.locator('#chatMenu summary').click()
    page.locator('#newChat').click()
    page.get_by_role('status').get_by_text('Сначала убери прикреплённое изображение').wait_for()
    assert page.evaluate("commands.filter(command => command.op === 'chat_history').length") == 1
    assert not page.evaluate("commands.some(command => command.op === 'new_chat')")
    assert page.locator('#prompt').input_value() == 'Черновик'
    page.evaluate("chatState('1')")
    page.locator('#attachmentChip').wait_for(state='hidden')
    page.locator('#chatMenu summary').click()
    assert page.evaluate('noxBack()')
    page.locator('#clearChat').wait_for(state='hidden')
    page.locator('#chatMenu summary').click()
    page.locator('#clearChat').click()
    page.wait_for_function("commands.some(command => command.op === 'clear')")
    page.evaluate("""chatState('1', {turns:[
      {id:'1', user:true, text:'Короткий вопрос', state:'complete', kind:'chat'},
      {id:'2', user:false, text:'Короткий ответ', state:'complete', kind:'chat'}
    ]})""")
    bubble = page.locator('.msg.user')
    bubble.wait_for()
    assert bubble.evaluate('element => element.offsetHeight') < 64
    assert bubble.locator('summary').evaluate('element => element.offsetHeight') == 48
    bubble.locator('summary').click()
    bubble.get_by_role('button', name='Изменить').wait_for()
    assert page.evaluate('noxBack()')
    bubble.get_by_role('button', name='Изменить').wait_for(state='hidden')
    page.locator('.msg.bot .msghead summary').click()
    page.get_by_role('button', name='Копировать').click()
    page.wait_for_function("commands.some(command => command.op === 'copy' && command.text === 'Короткий ответ')")
    page.locator('#composerTools summary').click()
    page.locator('#effortBtn').click()
    page.get_by_text('Qwen 3.5 2B', exact=True).last.click()
    page.locator('#cancelChoice').click()
    assert not page.evaluate("commands.some(command => command.op === 'choice')")
    page.locator('[data-tab=settings]').click()
    page.locator('#historyAccess').wait_for(state='hidden')
    page.locator('#chatMenu').wait_for(state='hidden')
    page.locator('#modelAccess').wait_for(state='hidden')
    assert page.locator('#screen-settings select').count() == 0
    page.locator('[data-tab=chat]').click()
    page.locator('#modelAccess').click()
    page.locator('#modelChoices').get_by_text('Qwen 3.5 2B').click()
    page.locator('#effortChoices').get_by_text('Глубоко').click()
    page.locator('#applyChoice').click()
    page.wait_for_function("commands.some(command => command.op === 'choice' && command.model === 1 && command.effort === 3)")
    page.evaluate("assistantEvent({type:'ack', op:'choice', ok:true})")
    page.evaluate("chatState('1', {tasks:[{title:'Открыть калькулятор',detail:'Калькулятор открыт',state:'verified'}]})")
    page.locator('[data-tab=actions]').click()
    page.get_by_text('Калькулятор открыт', exact=True).wait_for()
    page.locator('[data-filter=failed]').click()
    page.get_by_text('Нет действий с таким статусом.').wait_for()
    page.locator('[data-tab=chat]').click()
    page.locator('#modelAccess').click()
    page.locator('#modelChoices').get_by_text('Qwen 3.5 4B').click()
    page.evaluate("assistantEvent({type:'draft', text:'Из панели'})")
    page.locator('#effortSheet').wait_for(state='hidden')
    page.wait_for_function("document.querySelector('#prompt').value.includes('Из панели')")
    assert not page.locator('#screen-chat').get_attribute('hidden')
    assert not page.evaluate("commands.some(command => command.op === 'choice' && command.model === 2)")
    page.evaluate("""chatState('1', {busy:true, generating:true, turns:[
      {id:'1', user:true, text:'Запрос к модели', state:'complete', kind:'chat'}
    ]})""")
    page.locator('#thinking').wait_for()
    page.evaluate("assistantEvent({type:'partial', chatId:'1', text:'Начало'})")
    partial = page.locator('.msg.bot .msgtext')
    partial.get_by_text('Начало', exact=True).wait_for()
    partial.evaluate("""element => {
      const range = new Range();
      range.setStart(element.firstChild, 0);
      range.setEnd(element.firstChild, 3);
      getSelection().removeAllRanges();
      getSelection().addRange(range);
    }""")
    page.evaluate("""() => {
      assistantEvent({type:'partial', chatId:'1', text:'Начало ответа'});
      assistantEvent({type:'partial', chatId:'1', text:'Начало'});
      assistantEvent({type:'partial', chatId:'2', text:'Чужой ответ'});
      assistantEvent({type:'ack', op:'test', message:'Доставка завершена'});
    }""")
    page.get_by_text('Доставка завершена').wait_for()
    assert partial.text_content() == 'Начало ответа'
    assert page.evaluate('getSelection().toString()') == 'Нач'
    page.evaluate("""() => {
      chatState('1', {turns:[{id:'2', user:false, text:'Ответ прерван', state:'stopped', kind:'chat'}]});
      assistantEvent({type:'partial', chatId:'1', text:'Устаревший'});
      chatState('2', {busy:true, generating:true});
      assistantEvent({type:'partial', chatId:'1', text:'Из предыдущего запроса'});
      assistantEvent({type:'partial', chatId:'2', text:'В новом чате'});
    }""")
    page.get_by_text('В новом чате', exact=True).wait_for()
    assert partial.count() == 1
    assert page.locator('#prompt').input_value() == 'Другой'
    page.evaluate("chatState('2')")
    page.locator('#modelAccess').click()
    page.locator('#chatGptSetup').click()
    page.locator('#chatGptSignIn').click()
    page.wait_for_function("commands.some(command => command.op === 'chatgpt_sign_in')")
    page.evaluate("""window.cloudState = () => chatState('2', {chatGptConnected:true, chatGptAccount:'QA',
      chatGptSelected:'gpt-6.2-sol', chatGptModels:[{id:'gpt-6.2-sol',name:'GPT'},{id:'gpt-next',name:'GPT Next'}]}); cloudState()""")
    page.locator('#chatGptAgent').click()
    page.wait_for_function("commands.some(command => command.op === 'chatgpt_agent' && command.enabled === true)")
    page.locator('#chatGptProbe').click()
    page.wait_for_function("commands.some(command => command.op === 'chatgpt_probe')")
    page.locator('[data-tab=chat]').click()
    page.locator('#modelAccess').click()
    assert page.locator('#chatGptModel').input_value() == 'gpt-6.2-sol'
    page.locator('#chatGptModel').select_option('gpt-next')
    page.evaluate('cloudState()')
    page.locator('#cancelChoice').click()
    assert not page.evaluate("commands.some(command => command.op === 'chatgpt_model')")
    page.locator('#modelAccess').click()
    assert page.locator('#chatGptModel').input_value() == 'gpt-6.2-sol'
    page.locator('#chatGptModel').select_option('gpt-next')
    page.evaluate('cloudState()')
    page.locator('#applyChoice').click()
    page.wait_for_function("commands.some(command => command.op === 'chatgpt_model' && command.model === 'gpt-next')")
    page.locator('[data-tab=settings]').click()
    page.locator('#chatGptDisconnect').click()
    page.wait_for_function("commands.some(command => command.op === 'chatgpt_disconnect')")
    page.locator('[data-tab=actions]').click()
    page.locator('[data-filter=all]').click()
    page.evaluate("""chatState('2', {tasks:[{id:'42',title:'Тест восстановления',detail:'Сеанс прервался',state:'interrupted',canResume:true}]})""")
    page.get_by_role('button', name='Возобновить').click()
    page.wait_for_function("commands.some(command => command.op === 'resume_task' && command.task === '42')")
    assert not errors, errors
    print('WebView regression passed')
