"""Notifications contain release/control links only, never wallet data."""
import os, subprocess, sys, urllib.request

import json

job = os.environ.get('DISCOVERY_JOB')
stages = {
    'maintenance': ('maintenance check failed', 'Check release recovery and update discovery in the maintenance job.'),
    'prepare': ('update preparation failed', 'Inspect the prepare job before retrying the update.'),
}
title = 'ZEC Private update blocked: review required'
if job:
    reason, action = stages[job]
    title = 'ZEC Private ' + reason
    message = f'{title}. {action}'
else:
    message = sys.argv[1]
repo=os.environ['GITHUB_REPOSITORY']
link=f'https://github.com/{repo}/actions/runs/{os.environ["GITHUB_RUN_ID"]}'
if os.environ.get('MAKE_ISSUE')=='true':
    found = subprocess.check_output([
        'gh', 'api', f'repos/{repo}/issues?creator=github-actions%5Bbot%5D&state=open&per_page=100',
        '--paginate', '--slurp'], text=True, encoding='utf-8', timeout=45)
    existing = next((item['number'] for page in json.loads(found) for item in page
                     if 'pull_request' not in item and item['title'] == title
                     and item['user']['login'] == 'github-actions[bot]' and item['user']['type'] == 'Bot'), None)
    if existing is None:
        subprocess.check_output(['gh', 'issue', 'create', '--repo', repo, '--title', title,
                                 '--body', message + '\n\nWorkflow evidence: ' + link], timeout=45)
    elif job:
        print(f'{message} Already tracked in #{existing}. Current run: {link}')
        sys.exit(0)
url=os.environ.get('NTFY_URL','').strip()
if url:
    request=urllib.request.Request(url,data=(message+' '+link).encode(),headers={'Title':'ZEC Private','Priority':'default'},method='POST')
    # Suppress exceptions containing the secret topic URL.
    try:
        with urllib.request.urlopen(request,timeout=20) as response:
            if response.status!=200: raise RuntimeError('notification rejected')
    except Exception as error:
        raise SystemExit('ntfy notification failed: '+type(error).__name__)
    print('Push notification accepted by ntfy; phone delivery requires subscription.')
else:
    print('ntfy is not configured; use GitHub workflow and issue notifications.')
