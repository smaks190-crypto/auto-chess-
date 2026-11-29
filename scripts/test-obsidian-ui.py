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
    page.get_by_role('status').get_by_text('Сначала убери вложение').wait_for()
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
    answer_body = (
        "<think>Скрытое рассуждение</think>\n"
        "## План\n\nАбзац с **акцентом** и `кодом`.\n\n"
        "- Пункт один\n- Пункт два\n\n3. Третий\n4. Четвёртый\n\n"
        "```text\n<think>Литерал</think>\n```\n\n"
        "```javascript\nconst answer = 42;\n```\n\n"
        "<img src=x onerror=alert(1)>"
    )
    page.evaluate("""answer => {
      window.answerState = () => chatState('1', {turns:[
        {id:'1', user:true, text:'Короткий вопрос', state:'complete', kind:'chat'},
        {id:'2', user:false, text:answer, state:'complete', kind:'chat', elapsedMs:8200}
      ]});
      answerState();
    }""", answer_body)
    bubble = page.locator('.msg.user')
    bubble.wait_for()
    assert bubble.evaluate('element => element.offsetHeight') < 64
    edit = bubble.get_by_role('button', name='Изменить сообщение')
    assert edit.evaluate('element => element.offsetHeight') == 44
    edit.click()
    page.locator('#editingBanner').wait_for()
    assert page.locator('#prompt').input_value() == 'Короткий вопрос'
    assert page.locator('#prompt').evaluate('el => el === document.activeElement')
    page.locator('#prompt').fill('Промежуточная правка')
    assert page.evaluate('noxBack()')
    page.locator('#editingBanner').wait_for(state='hidden')
    assert page.locator('#prompt').input_value() == 'Черновик'
    assert edit.evaluate('element => document.activeElement === element')
    assert not page.evaluate("commands.some(command => command.op === 'chat_edit')")
    edit.click()
    page.locator('#prompt').fill('Новая редакция исходного вопроса')
    page.get_by_role('button', name='Отправить исправление').click()
    page.wait_for_function("""commands.some(c => c.op === 'chat_edit' && c.message === '1' &&
      c.text === 'Новая редакция исходного вопроса')""")
    page.evaluate("""assistantEvent({type:'ack',op:'chat_edit',ok:false,message:'Проверь текст'})""")
    page.get_by_text('Проверь текст', exact=True).wait_for()
    assert page.locator('#prompt').input_value() == 'Новая редакция исходного вопроса'
    page.get_by_role('button', name='Отправить исправление').click()
    page.wait_for_function("commands.filter(c => c.op === 'chat_edit').length === 2")
    page.evaluate("""chatState('new-branch'); assistantEvent({type:'ack',op:'chat_edit',ok:true})""")
    page.locator('#editingBanner').wait_for(state='hidden')
    assert page.locator('#prompt').input_value() == ''
    page.evaluate("answerState()")
    page.wait_for_function("document.querySelector('#prompt').value === 'Черновик'")
    reply = page.locator('.msg.bot')
    assert reply.get_by_role('heading', name='План').count() == 1
    assert reply.locator('ul li').count() == 2 and reply.locator('ol li').count() == 2
    assert reply.locator('ol li').first.get_attribute('value') == '3'
    assert reply.locator('strong').text_content() == 'акцентом'
    assert reply.get_by_text('Скрытое рассуждение').count() == 0
    assert reply.locator('.reply-time').text_content() == 'За 8,2 с'
    assert reply.get_by_text('<img src=x onerror=alert(1)>', exact=True).count() == 1
    assert reply.locator('img').count() == 0
    assert reply.locator('.msghead summary').count() == 0
    assert reply.locator('.reply-actions button').count() == 3
    assert reply.locator('.reply-actions').inner_text().strip() == ''
    reply.get_by_role('button', name='Копировать', exact=True).click()
    page.wait_for_function("commands.some(command => command.op === 'copy_reply' && command.message === '2')")
    assert reply.locator('.reply-code--prose').get_by_text('Готовый текст').count() == 1
    assert reply.locator('.syntax-keyword').text_content() == 'const'
    assert reply.locator('.syntax-number').text_content() == '42'
    reply.get_by_role('button', name='Копировать блок').first.click()
    page.wait_for_function("commands.some(command => command.op === 'copy' && command.text === '<think>Литерал</think>')")
    reply.get_by_role('button', name='Копировать блок').last.click()
    page.wait_for_function("commands.some(command => command.op === 'copy' && command.text === 'const answer = 42;')")
    page.locator('#prompt').fill('')
    reply.get_by_role('button', name='Новый ответ').click()
    page.wait_for_function("commands.some(command => command.op === 'chat_regenerate' && command.message === '2')")
    reply.get_by_role('button', name='Начать ветвь').click()
    page.wait_for_function("commands.some(command => command.op === 'chat_branch' && command.message === '2')")
    page.locator('#addFile').click()
    page.wait_for_function("commands.some(command => command.op === 'pick_file' && Object.keys(command).length === 1)")
    page.evaluate("chatState('1', {attachmentName:'notes.txt'})")
    page.get_by_text('notes.txt · убрать', exact=True).wait_for()
    page.locator('#attachmentChip').click()
    page.wait_for_function("commands.some(command => command.op === 'remove_image')")
    page.evaluate("answerState()")
    page.locator('#attachmentChip').wait_for(state='hidden')
    assert page.locator('#composerTools,#mode,#chatModeSwitcher,#chatScreenContext').count() == 0
    assert page.locator('header #modelAccess').count() == 0
    assert page.locator('.composer .controls #modelAccess + #effortAccess + #dictationMic').count() == 1
    page.locator('#modelAccess').click()
    page.locator('#activeModelChoice').select_option('local:1')
    page.locator('#cancelChoice').click()
    assert not page.evaluate("commands.some(command => command.op === 'choice')")
    page.locator('[data-tab=settings]').click()
    page.locator('#historyAccess').wait_for(state='hidden')
    page.locator('#chatMenu').wait_for(state='hidden')
    page.locator('#modelAccess').wait_for(state='hidden')
    assert page.locator('#screen-settings select').count() == 0
    assert page.locator('#screen-settings #phoneMcpSettings').count() == 0
    page.locator('[data-tab=connectors]').click()
    page.locator('#screen-connectors').wait_for()
    page.wait_for_function("commands.some(c => c.op === 'page' && c.page === 'connectors')")
    assert page.locator('#phoneMcpStatus').text_content() == 'Не настроено'
    page.locator('#phoneMcpSettings').click()
    page.wait_for_function("commands.some(command => command.op === 'phone_mcp_settings' && Object.keys(command).length === 1)")
    page.locator('#githubSettings').click()
    page.locator('#customConnectorSettings').click()
    page.wait_for_function("commands.some(c => c.op === 'github_settings' && Object.keys(c).length === 1) && commands.some(c => c.op === 'custom_connector_settings' && Object.keys(c).length === 1)")
    page.evaluate("chatState('1', {phoneMcpStatus:'Проверено на телефоне', githubStatus:'Подключён', customConnectorStatus:'Настроено: 2'})")
    page.get_by_text('Проверено на телефоне', exact=True).wait_for()
    assert page.locator('#githubStatus').text_content() == 'Подключён'
    assert page.locator('#customConnectorStatus').text_content() == 'Настроено: 2'
    page.locator('[data-tab=chat]').click()
    page.locator('#modelAccess').click()
    page.locator('#activeModelChoice').select_option('local:1')
    page.locator('#effortChoices').wait_for(state='hidden')
    page.locator('#applyChoice').click()
    page.wait_for_function("commands.some(c => c.op === 'choice' && c.model === 1 && c.effort === 0)")
    page.evaluate("assistantEvent({type:'ack', op:'choice', ok:true}); chatState('1', {loaded:true, modelIndex:1})")
    page.get_by_role('button', name='Выбрать модель: Qwen 3.5 2B').wait_for()
    page.locator('#effortAccess').click()
    page.locator('#activeModelChoice').wait_for(state='hidden')
    page.locator('#effortChoices').get_by_text('С размышлением', exact=True).click()
    page.locator('#applyChoice').click()
    page.wait_for_function("commands.some(c => c.op === 'choice' && c.model === 1 && c.effort === 3)")
    page.evaluate("assistantEvent({type:'ack', op:'choice', ok:true})")
    for index in (1, 2):
        page.evaluate("index => chatState('1', {loaded:true, modelIndex:index, effort:2})", index)
        page.get_by_role('button', name='Мышление: С размышлением', exact=True).click()
        assert page.locator('#effortChoices label').all_text_contents() == [
            'Авто', 'Без размышления', 'С размышлением'
        ]
        assert page.locator('#effortChoices input:checked').input_value() == '3'
        page.locator('#applyChoice').click()
    assert page.evaluate("commands.filter(command => command.op === 'choice').length") == 2
    page.evaluate("chatState('1', {tasks:[{title:'Открыть калькулятор',detail:'Калькулятор открыт',state:'verified'}]})")
    page.locator('[data-tab=actions]').click()
    page.get_by_text('Калькулятор открыт', exact=True).wait_for()
    page.locator('[data-filter=failed]').click()
    page.get_by_text('Нет действий с таким статусом.').wait_for()
    page.locator('[data-tab=chat]').click()
    page.locator('#modelAccess').click()
    page.locator('#activeModelChoice').select_option('local:2')
    page.evaluate("assistantEvent({type:'draft', text:'Из панели'})")
    page.locator('#effortSheet').wait_for(state='hidden')
    page.wait_for_function("document.querySelector('#prompt').value.includes('Из панели')")
    assert not page.locator('#screen-chat').get_attribute('hidden')
    assert not page.evaluate("commands.some(command => command.op === 'choice' && command.model === 2)")
    page.evaluate("""chatState('1', {busy:true, generating:true, elapsedMs:1400,
      agentRunning:true, agentStep:'Открываю калькулятор', turns:[
      {id:'1', user:true, text:'Запрос к модели', state:'complete', kind:'chat'}
    ]})""")
    page.locator('#thinking').wait_for()
    assert page.locator('#thinkingLabel').text_content() == 'Открываю калькулятор'
    page.locator('#thinkingElapsed').wait_for()
    page.evaluate("""assistantEvent({type:'partial', chatId:'1', text:'<thi'});
      assistantEvent({type:'partial', chatId:'1', text:'<think>Скрытое рассуждение'});
      assistantEvent({type:'ack',op:'test',message:'Проверка потока'})""")
    page.get_by_text('Проверка потока').wait_for()
    assert page.locator('.msg.bot').count() == 0
    page.evaluate("assistantEvent({type:'partial', chatId:'1', text:'<think>Скрытое рассуждение</think>Начало'})")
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
      assistantEvent({type:'partial', chatId:'1', text:'<think>Скрытое рассуждение</think>Начало ответа'});
      assistantEvent({type:'partial', chatId:'1', text:'<think>Скрытое рассуждение</think>Начало'});
      assistantEvent({type:'partial', chatId:'2', text:'Чужой ответ'});
      assistantEvent({type:'ack', op:'test', message:'Доставка завершена'});
    }""")
    page.get_by_text('Доставка завершена').wait_for()
    assert partial.text_content() == 'Начало ответа'
    assert page.evaluate('getSelection().toString()') == 'Нач'
    page.evaluate("""chatState('1', {turns:[
      {id:'1', user:true, text:'Запрос к модели', state:'complete', kind:'chat'},
      {id:'2', user:false, text:'Начало ответа\\n\\n## Итог', state:'complete', kind:'chat', elapsedMs:2500}
    ]})""")
    page.get_by_text('За 2,5 с', exact=True).wait_for()
    assert page.evaluate('getSelection().toString()') == 'Нач'
    page.evaluate('getSelection().removeAllRanges()')
    page.get_by_role('heading', name='Итог', exact=True).wait_for()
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
    page.wait_for_function("commands.some(c => c.op === 'chatgpt_sign_in')")
    page.evaluate("""window.cloudState = (extra = {}) => chatState('2', {
      chatGptConnected:true, chatGptAccount:'QA', loaded:true,
      activeCloud:true, chatGptSelected:'gpt-6.2-sol', chatGptEffort:'medium',
      chatGptModels:[{id:'gpt-basic',name:'GPT Basic',efforts:['none']},
        {id:'gpt-6.2-sol',name:'GPT 6.2 Ultra Professional Extended Reasoning',efforts:['minimal','low','medium','high','xhigh','max']},
        {id:'gpt-simple',name:'GPT Simple',efforts:[]}], ...extra
    }); cloudState()""")
    page.locator('#chatGptUsageStatus').wait_for(state='hidden')
    page.evaluate("cloudState({chatGptUsageStatus:'Проверь доступ в ChatGPT'})")
    page.get_by_text('Проверь доступ в ChatGPT', exact=True).wait_for()
    assert page.locator('#chatGptAgent,#chatGptUsageLink,#activeGptPlan,#chatGptOpen').count() == 0
    page.locator('#chatGptProbe').click()
    page.wait_for_function("commands.some(c => c.op === 'chatgpt_probe')")

    page.locator('[data-tab=chat]').click()
    picker = page.locator('#activeModelChoice')
    model_button = page.get_by_role('button', name='Выбрать модель: GPT 6.2 Ultra Professional Extended Reasoning')
    effort_button = page.locator('#effortAccess')
    for width in (320, 360, 412):
        page.set_viewport_size({'width': width, 'height': 892})
        assert page.locator('.nav button').count() == 4
        connector_box = page.locator('[data-tab=connectors]').bounding_box()
        assert connector_box['height'] >= 48
        assert connector_box['x'] + connector_box['width'] <= width
        assert page.locator('[data-tab=connectors]').text_content().strip() == 'Коннекторы'
        prompt_box = page.locator('#prompt').bounding_box()
        model_box = model_button.bounding_box()
        effort_box = effort_button.bounding_box()
        send_box = page.locator('#send').bounding_box()
        assert prompt_box['width'] >= width - 48
        assert prompt_box['y'] + prompt_box['height'] <= model_box['y']
        assert model_box['height'] >= 44 and effort_box['height'] >= 44
        assert send_box['width'] >= 48 and send_box['x'] + send_box['width'] <= width

    model_button.click()
    assert picker.locator('option[value^="gpt:"]').count() == 3
    assert picker.input_value() == 'gpt:gpt-6.2-sol'
    page.locator('#chatGptUsage').wait_for()
    page.locator('#effortChoices').wait_for(state='hidden')
    picker.select_option('gpt:gpt-simple')
    page.locator('#cancelChoice').click()
    assert not page.evaluate("commands.some(c => c.op === 'chatgpt_choice')")
    assert model_button.evaluate('button => document.activeElement === button')

    effort_button.click()
    current_effort = page.locator('#effortChoices input:checked')
    assert current_effort.input_value() == 'medium'
    assert page.locator('#effortChoices label').all_text_contents() == [
        'Минимально','Быстро','Стандарт','Глубоко','Очень глубоко','Максимально'
    ]
    page.locator('#effortChoices').get_by_text('Очень глубоко', exact=True).click()
    page.evaluate('cloudState()')
    assert current_effort.input_value() == 'xhigh'
    page.locator('#applyChoice').click()
    page.wait_for_function("commands.some(c => c.op === 'chatgpt_choice' && c.model === 'gpt-6.2-sol' && c.effort === 'xhigh')")
    page.evaluate("assistantEvent({type:'ack',op:'chatgpt_choice',ok:true}); cloudState({chatGptEffort:'xhigh'})")
    page.get_by_role('button', name='Мышление: Очень глубоко').wait_for()
    model_button.click()
    picker.select_option('gpt:gpt-simple')
    page.locator('#applyChoice').click()
    page.wait_for_function("commands.some(c => c.op === 'chatgpt_choice' && c.model === 'gpt-simple' && c.effort === 'auto')")
    page.evaluate("""assistantEvent({type:'ack',op:'chatgpt_choice',ok:true});
      cloudState({chatGptSelected:'gpt-simple',chatGptEffort:'auto'})""")
    page.get_by_role('button', name='Выбрать модель: GPT Simple').wait_for()
    effort_button.click()
    assert current_effort.input_value() == 'auto'
    assert page.locator('#effortChoices input').count() == 1
    assert page.evaluate('noxBack()')
    page.locator('#effortSheet').wait_for(state='hidden')
    assert effort_button.evaluate('button => document.activeElement === button')
    page.locator('#prompt').fill('Обычная отправка')
    page.locator('#send').click()
    page.wait_for_function("commands.some(c => c.op === 'send' && c.text === 'Обычная отправка' && c.agent === false)")
    page.evaluate("assistantEvent({type:'ack',op:'send',ok:true})")
    assert not page.evaluate("commands.some(c => ['chatgpt_open_chat','chatgpt_usage','chat_mode','chatgpt_agent'].includes(c.op))")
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
