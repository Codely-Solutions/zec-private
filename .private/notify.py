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
make_issue = os.environ.get('MAKE_ISSUE') == 'true'
pending = title + ' (push pending)'
existing = None
if make_issue:
    found = subprocess.check_output([
        'gh', 'api', f'repos/{repo}/issues?creator=github-actions%5Bbot%5D&state=open&per_page=100',
        '--paginate', '--slurp'], text=True, encoding='utf-8', timeout=45)
    issues = {item['title']: item['number'] for page in json.loads(found) for item in page
              if item['title'] in (title, pending) and 'pull_request' not in item
              and (item.get('user') or {}).get('login') == 'github-actions[bot]'
              and item['user']['type'] == 'Bot'}
    existing = issues.get(title)
    if job and existing is not None:
        print(f'{message} Already tracked in #{existing}. Current run: {link}')
        sys.exit(0)
    if job:
        existing = issues.get(pending)


def open_issue(subject):
    subprocess.check_output(['gh', 'issue', 'create', '--repo', repo, '--title', subject,
                             '--body', message + '\n\nWorkflow evidence: ' + link], timeout=45)


url = os.environ.get('NTFY_URL', '').strip()
if make_issue and not job and existing is None:
    open_issue(title)
if url:
    # Leave the exception handler before any GitHub failure can chain the private URL.
    failure = None
    try:
        request = urllib.request.Request(url, data=(message+' '+link).encode(),
                                         headers={'Title':'ZEC Private','Priority':'default'}, method='POST')
        with urllib.request.urlopen(request, timeout=20) as response:
            if response.status != 200:
                raise RuntimeError('notification rejected')
    except Exception as error:
        failure = type(error).__name__
    if failure:
        if make_issue and job and existing is None:
            open_issue(pending)
        raise SystemExit('ntfy notification failed: '+failure)
    print('Push notification accepted by ntfy; phone delivery requires subscription.')
else:
    print('ntfy is not configured; use GitHub workflow and issue notifications.')

if make_issue and job:
    if existing is None:
        open_issue(title)
    elif url:
        subprocess.check_output(['gh', 'api', '--method', 'PATCH', f'repos/{repo}/issues/{existing}',
                                 '-f', 'title=' + title], timeout=45)
